package sistdist.banco.controle;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.rmi.Remote;
import java.rmi.server.UnicastRemoteObject;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentSkipListMap;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoDados;
import sistdist.banco.comum.Transacao;

/**
 * Dublê da camada de dados (tarefa B11): implementação de {@link ServicoDados}
 * num único processo, para testar a camada de controle sem a Parte C.
 *
 * <pre>
 * java -cp target/banco-virtual.jar sistdist.banco.controle.DadosFalso [opções]
 *   --nao-pronto N   pronto() devolve false nos primeiros N segundos (teste do B9)
 *   --atraso MS      espera MS ms entre ler e gravar os saldos (padrão 20)
 *   --sem-disco      não grava em dados/dados-falso.bin
 * </pre>
 *
 * <p>De propósito, a transferência lê os dois saldos, espera {@code --atraso}
 * ms e só então grava, sem nenhuma trava própria. Se a camada de controle não
 * travasse as duas contas, transferências concorrentes perderiam atualizações
 * e a auditoria ficaria divergente. O estado é gravado em disco para que o
 * dublê possa ser derrubado e religado (teste do B8).
 */
public final class DadosFalso implements ServicoDados {

    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Path ARQUIVO = Paths.get("dados", "dados-falso.bin");
    private static final Path TEMPORARIO = Paths.get("dados", "dados-falso.bin.tmp");

    private static DadosFalso instancia;
    private static Remote stub;

    static final class Conta implements Serializable {
        private static final long serialVersionUID = 1L;
        final long id;
        final String nome;
        final String senhaHash;
        volatile long saldo;
        final ArrayList<Transacao> extrato = new ArrayList<>();

        Conta(long id, String nome, String senhaHash, long saldo) {
            this.id = id;
            this.nome = nome;
            this.senhaHash = senhaHash;
            this.saldo = saldo;
        }
    }

    static final class Estado implements Serializable {
        private static final long serialVersionUID = 1L;
        final ConcurrentSkipListMap<Long, Conta> contas = new ConcurrentSkipListMap<>();
        final ConcurrentHashMap<String, Resposta<Void>> aplicadas = new ConcurrentHashMap<>();
    }

    private final Estado estado;
    private final long prontoEm;
    private final long atrasoMs;
    private final boolean disco;

    private DadosFalso(Estado estado, long segundosNaoPronto, long atrasoMs, boolean disco) {
        this.estado = estado;
        this.prontoEm = System.currentTimeMillis() + segundosNaoPronto * 1000;
        this.atrasoMs = atrasoMs;
        this.disco = disco;
    }

    public static void main(String[] args) throws Exception {
        long naoPronto = 0;
        long atraso = 20;
        boolean disco = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--nao-pronto" -> naoPronto = Long.parseLong(args[++i]);
                case "--atraso" -> atraso = Long.parseLong(args[++i]);
                case "--sem-disco" -> disco = false;
                default -> {
                    System.err.println("opção desconhecida: " + args[i]);
                    System.exit(1);
                }
            }
        }
        Estado estado = disco ? carrega() : new Estado();
        instancia = new DadosFalso(estado, naoPronto, atraso, disco);
        stub = UnicastRemoteObject.exportObject(instancia, 0);
        Configuracao.registrar(Configuracao.DADOS, stub);
        log("registrado como \"Dados\" com " + estado.contas.size() + " contas; atraso " + atraso
                + " ms; " + (naoPronto > 0 ? "não pronto por " + naoPronto + " s" : "pronto"));
        new CountDownLatch(1).await();
    }

    @Override
    public boolean pronto() {
        return System.currentTimeMillis() >= prontoEm;
    }

    @Override
    public long maiorIdConta() {
        return estado.contas.isEmpty() ? 0 : estado.contas.lastKey();
    }

    @Override
    public synchronized Resposta<Void> criaConta(long idConta, String nome, String senhaHash, String idOperacao) {
        Resposta<Void> anterior = estado.aplicadas.get(idOperacao);
        if (anterior != null) {
            return anterior;
        }
        Resposta<Void> r;
        if (estado.contas.containsKey(idConta)) {
            r = Resposta.falha("Já existe uma conta com esse número");
        } else if (nomeJaExiste(nome)) {
            r = Resposta.falha("Já existe uma conta com esse nome");
        } else {
            Conta c = new Conta(idConta, nome, senhaHash, Configuracao.SALDO_INICIAL_CENTAVOS);
            c.extrato.add(new Transacao(idOperacao, System.currentTimeMillis(), Transacao.Tipo.ABERTURA, 0,
                    Configuracao.SALDO_INICIAL_CENTAVOS, Configuracao.SALDO_INICIAL_CENTAVOS));
            estado.contas.put(idConta, c);
            r = Resposta.sucesso(null);
            log("conta " + idConta + " criada: " + nome);
        }
        estado.aplicadas.put(idOperacao, r);
        salva();
        return r;
    }

    @Override
    public boolean confereCredenciais(long idConta, String senhaHash) {
        Conta c = estado.contas.get(idConta);
        return c != null && c.senhaHash.equals(senhaHash);
    }

    @Override
    public Resposta<Long> consultaSaldo(long idConta) {
        Conta c = estado.contas.get(idConta);
        return c == null ? Resposta.falha("Conta inexistente") : Resposta.sucesso(c.saldo);
    }

    @Override
    public synchronized Resposta<ArrayList<Transacao>> consultaExtrato(long idConta) {
        Conta c = estado.contas.get(idConta);
        return c == null ? Resposta.falha("Conta inexistente") : Resposta.sucesso(new ArrayList<>(c.extrato));
    }

    @Override
    public ArrayList<ContaResumo> pesquisaPorNome(String trecho) {
        String busca = normaliza(trecho);
        ArrayList<ContaResumo> achadas = new ArrayList<>();
        for (Conta c : estado.contas.values()) {
            if (normaliza(c.nome).contains(busca)) {
                achadas.add(new ContaResumo(c.id, c.nome));
            }
        }
        return achadas;
    }

    @Override
    public Resposta<Void> transfere(long idOrigem, long idDestino, long valorCentavos, String idOperacao) {
        Resposta<Void> anterior = estado.aplicadas.get(idOperacao);
        if (anterior != null) {
            log("transferência " + idOperacao.substring(0, 8) + " repetida: devolvendo o resultado anterior");
            return anterior;
        }
        Conta origem = estado.contas.get(idOrigem);
        Conta destino = estado.contas.get(idDestino);
        if (origem == null || destino == null) {
            return Resposta.falha("Conta inexistente");
        }
        if (idOrigem == idDestino || valorCentavos <= 0) {
            return Resposta.falha("Transferência inválida");
        }
        // Leitura e escrita separadas por uma pausa, sem trava local: só a trava
        // distribuída da camada de controle impede a perda de atualizações.
        long saldoOrigem = origem.saldo;
        long saldoDestino = destino.saldo;
        if (saldoOrigem < valorCentavos) {
            Resposta<Void> r = Resposta.falha("Saldo insuficiente");
            estado.aplicadas.put(idOperacao, r);
            return r;
        }
        dorme(atrasoMs);
        long agora = System.currentTimeMillis();
        synchronized (this) {
            origem.saldo = saldoOrigem - valorCentavos;
            destino.saldo = saldoDestino + valorCentavos;
            origem.extrato.add(new Transacao(idOperacao, agora, Transacao.Tipo.ENVIO, idDestino,
                    valorCentavos, origem.saldo));
            destino.extrato.add(new Transacao(idOperacao, agora, Transacao.Tipo.RECEBIMENTO, idOrigem,
                    valorCentavos, destino.saldo));
            estado.aplicadas.put(idOperacao, Resposta.sucesso(null));
            salva();
        }
        return Resposta.sucesso(null);
    }

    @Override
    public Auditoria auditoria() {
        long montante = 0;
        int quantidade = 0;
        for (Conta c : estado.contas.values()) {
            montante += c.saldo;
            quantidade++;
        }
        return new Auditoria(montante, quantidade);
    }

    // ------------------------------------------------------------------

    private boolean nomeJaExiste(String nome) {
        String n = normaliza(nome);
        for (Conta c : estado.contas.values()) {
            if (normaliza(c.nome).equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static String normaliza(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private synchronized void salva() {
        if (!disco) {
            return;
        }
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(estado);
            out.flush();
            Files.createDirectories(ARQUIVO.getParent());
            Files.write(TEMPORARIO, bytes.toByteArray());
            Files.move(TEMPORARIO, ARQUIVO, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log("falha ao gravar: " + e);
        }
    }

    private static Estado carrega() {
        if (!Files.exists(ARQUIVO)) {
            return new Estado();
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(Files.readAllBytes(ARQUIVO)))) {
            return (Estado) in.readObject();
        } catch (IOException | ClassNotFoundException e) {
            log("não foi possível ler " + ARQUIVO + " (" + e + "); começando vazio");
            return new Estado();
        }
    }

    private static void dorme(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void log(String mensagem) {
        System.out.println(LocalTime.now().format(HORA) + " [dados-falso] " + mensagem);
    }
}
