package sistdist.banco.controle;

import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoControle;
import sistdist.banco.comum.Transacao;

/**
 * Driver de teste da camada de controle (tarefa B11). Faz o papel do gateway:
 * busca "Controle" no servidor de nomes e chama {@link ServicoControle}
 * diretamente.
 *
 * <pre>
 * java -cp target/banco-virtual.jar sistdist.banco.controle.TesteControle [modo]
 *   basico   (padrão) roteiro completo com verificações, termina com o resumo
 *   carga    transferências sem parar entre duas contas, com a auditoria a cada
 *            segundo; use enquanto derruba réplicas com kill -9 (Ctrl+C encerra)
 *   logins N abre N sessões e as deixa abertas (teste do B4)
 * </pre>
 */
public final class TesteControle {

    @FunctionalInterface
    interface Chamada<T> {
        T executa(ServicoControle c) throws RemoteException;
    }

    private static volatile ServicoControle controle;
    private static int verificacoesOk;
    private static final List<String> falhas = new ArrayList<>();

    private TesteControle() {}

    public static void main(String[] args) throws Exception {
        String modo = args.length > 0 ? args[0] : "basico";
        switch (modo) {
            case "basico" -> basico();
            case "carga" -> carga();
            case "logins" -> logins(args.length > 1 ? Integer.parseInt(args[1]) : 3);
            default -> {
                System.err.println("uso: TesteControle [basico|carga|logins N]");
                System.exit(1);
            }
        }
        System.exit(falhas.isEmpty() ? 0 : 1);
    }

    // ------------------------------------------------------------------

    private static void basico() throws Exception {
        String s = UUID.randomUUID().toString().substring(0, 4);
        titulo("Abertura de contas (sufixo " + s + ")");
        Auditoria antes = valor(chama(c -> c.consultaAuditoria()));
        long ana = valor(chama(c -> c.abreConta("Ana " + s, "senha-ana")));
        long bruno = valor(chama(c -> c.abreConta("Bruno " + s, "senha-bruno")));
        long carla = valor(chama(c -> c.abreConta("Carla " + s, "senha-carla")));
        confere("ids diferentes", ana != bruno && bruno != carla && ana != carla);
        confere("ids crescentes", ana < bruno && bruno < carla);
        recusa("nome repetido (maiúsculas e espaços)", chama(c -> c.abreConta("  ana   " + s.toUpperCase() + " ", "x")));
        recusa("nome vazio", chama(c -> c.abreConta("   ", "x")));

        titulo("Autenticação");
        recusa("senha errada", chama(c -> c.autentica(ana, "errada")));
        recusa("conta inexistente", chama(c -> c.autentica(999_999_999L, "x")));
        String tAna = valor(chama(c -> c.autentica(ana, "senha-ana")));
        String tBruno = valor(chama(c -> c.autentica(bruno, "senha-bruno")));
        recusa("token inventado", chama(c -> c.consultaSaldo("token-que-nao-existe")));

        titulo("Saldo e pesquisa");
        confere("saldo inicial de $1.000,00", valor(chama(c -> c.consultaSaldo(tAna))) == 100_000L);
        ArrayList<ContaResumo> achadas = valor(chama(c -> c.pesquisaPorNome(tAna, s)));
        confere("pesquisa acha as 3 contas", achadas.size() == 3);

        titulo("Transferências recusadas");
        recusa("valor zero", chama(c -> c.realizaTransferencia(tAna, bruno, 0, id())));
        recusa("valor negativo", chama(c -> c.realizaTransferencia(tAna, bruno, -500, id())));
        recusa("para a própria conta", chama(c -> c.realizaTransferencia(tAna, ana, 100, id())));
        recusa("conta inexistente", chama(c -> c.realizaTransferencia(tAna, 999_999_999L, 100, id())));
        recusa("saldo insuficiente", chama(c -> c.realizaTransferencia(tAna, bruno, 100_001, id())));

        titulo("Idempotência (mesmo idOperacao duas vezes)");
        String op = id();
        aceita("primeira vez", chama(c -> c.realizaTransferencia(tAna, carla, 1_000, op)));
        aceita("repetição", chama(c -> c.realizaTransferencia(tAna, carla, 1_000, op)));
        confere("aplicada uma única vez", valor(chama(c -> c.consultaSaldo(tAna))) == 99_000L);

        titulo("Concorrência: 50 transferências Ana->Bruno e 50 Bruno->Ana ao mesmo tempo");
        long anaAntes = valor(chama(c -> c.consultaSaldo(tAna)));
        long brunoAntes = valor(chama(c -> c.consultaSaldo(tBruno)));
        AtomicInteger okAB = new AtomicInteger();
        AtomicInteger okBA = new AtomicInteger();
        AtomicInteger ocupado = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<?>> futuros = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            futuros.add(pool.submit(() -> transfereContando(tAna, bruno, okAB, ocupado)));
            futuros.add(pool.submit(() -> transfereContando(tBruno, ana, okBA, ocupado)));
        }
        long inicio = System.currentTimeMillis();
        for (Future<?> f : futuros) {
            f.get();
        }
        pool.shutdown();
        long anaDepois = valor(chama(c -> c.consultaSaldo(tAna)));
        long brunoDepois = valor(chama(c -> c.consultaSaldo(tBruno)));
        System.out.printf("    %d ok A->B, %d ok B->A, %d recusadas por trava ocupada, %d ms%n",
                okAB.get(), okBA.get(), ocupado.get(), System.currentTimeMillis() - inicio);
        confere("saldo da Ana bate com as transferências aceitas",
                anaDepois == anaAntes - 100L * okAB.get() + 100L * okBA.get());
        confere("Ana + Bruno não mudou", anaDepois + brunoDepois == anaAntes + brunoAntes);

        titulo("Sessões replicadas (30 consultas; cada uma pode cair numa réplica diferente)");
        int ok = 0;
        for (int i = 0; i < 30; i++) {
            if (chama(c -> c.consultaSaldo(tBruno)).ok()) {
                ok++;
            }
        }
        confere("as 30 consultas aceitaram o token", ok == 30);

        titulo("Extrato");
        ArrayList<Transacao> extrato = valor(chama(c -> c.consultaExtrato(tAna)));
        confere("começa com ABERTURA", !extrato.isEmpty() && extrato.get(0).tipo() == Transacao.Tipo.ABERTURA);
        confere("tem as transferências da Ana", extrato.size() == 2 + okAB.get() + okBA.get());

        titulo("Logout");
        aceita("logout", chama(c -> c.encerraSessao(tAna)));
        recusa("token depois do logout", chama(c -> c.consultaSaldo(tAna)));
        aceita("logout repetido", chama(c -> c.encerraSessao(tAna)));

        titulo("Auditoria");
        Auditoria depois = valor(chama(c -> c.consultaAuditoria()));
        System.out.printf("    montante %d centavos, %d contas%n", depois.montanteCentavos(), depois.quantidadeContas());
        confere("montante = contas x $1.000,00", depois.consistente());
        confere("3 contas a mais que no início", depois.quantidadeContas() == antes.quantidadeContas() + 3);

        System.out.println();
        System.out.println("RESULTADO: " + verificacoesOk + " verificações ok, " + falhas.size() + " falharam");
        for (String f : falhas) {
            System.out.println("  FALHOU: " + f);
        }
    }

    private static void transfereContando(String token, long destino, AtomicInteger ok, AtomicInteger ocupado) {
        try {
            Resposta<Void> r = chama(c -> c.realizaTransferencia(token, destino, 100, id()));
            if (r.ok()) {
                ok.incrementAndGet();
            } else if (OperacoesControle.OCUPADO.equals(r.mensagem())) {
                ocupado.incrementAndGet();
            } else {
                System.out.println("    recusada: " + r.mensagem());
            }
        } catch (Exception e) {
            System.out.println("    erro: " + e);
        }
    }

    // ------------------------------------------------------------------

    private static void carga() throws Exception {
        String s = UUID.randomUUID().toString().substring(0, 4);
        long a = valor(chama(c -> c.abreConta("Carga A " + s, "a")));
        long b = valor(chama(c -> c.abreConta("Carga B " + s, "b")));
        String ta = valor(chama(c -> c.autentica(a, "a")));
        String tb = valor(chama(c -> c.autentica(b, "b")));
        System.out.println("Carga entre as contas " + a + " e " + b + " (Ctrl+C para parar)");
        long ok = 0;
        long recusadas = 0;
        long ultimo = System.currentTimeMillis();
        for (long i = 0; ; i++) {
            boolean ida = i % 2 == 0;
            String idOp = id(); // reaproveitado em caso de repetição dentro de chama()
            Resposta<Void> r = chama(c -> c.realizaTransferencia(ida ? ta : tb, ida ? b : a, 100, idOp));
            if (r.ok()) {
                ok++;
            } else {
                recusadas++;
                System.out.println("  recusada: " + r.mensagem());
            }
            if (System.currentTimeMillis() - ultimo >= 1000) {
                ultimo = System.currentTimeMillis();
                Resposta<Auditoria> au = chama(c -> c.consultaAuditoria());
                String linha = au.ok()
                        ? au.valor().montanteCentavos() + " centavos em " + au.valor().quantidadeContas()
                          + " contas | " + (au.valor().consistente() ? "OK" : "DIVERGENTE")
                        : au.mensagem();
                System.out.printf("transferências ok %d, recusadas %d | montante %s%n", ok, recusadas, linha);
            }
        }
    }

    private static void logins(int n) throws Exception {
        String s = UUID.randomUUID().toString().substring(0, 4);
        for (int i = 1; i <= n; i++) {
            String nome = "Login " + i + " " + s;
            long conta = valor(chama(c -> c.abreConta(nome, "x")));
            String token = valor(chama(c -> c.autentica(conta, "x")));
            System.out.println("conta " + conta + " com sessão " + token);
        }
    }

    // ------------------------------------------------------------------

    /** Chama o controle; em RemoteException busca "Controle" de novo e repete o mesmo pedido. */
    private static <T> T chama(Chamada<T> chamada) throws InterruptedException {
        for (int tentativa = 1; ; tentativa++) {
            try {
                ServicoControle c = controle;
                if (c == null) {
                    c = (ServicoControle) Configuracao.buscar(Configuracao.CONTROLE);
                    controle = c;
                }
                return chamada.executa(c);
            } catch (RemoteException | NotBoundException e) {
                controle = null;
                if (tentativa >= 15) {
                    throw new IllegalStateException("controle indisponível", e);
                }
                System.out.println("  controle não respondeu (" + e.getClass().getSimpleName()
                        + "); buscando \"Controle\" de novo...");
                Thread.sleep(1000);
            }
        }
    }

    private static <T> T valor(Resposta<T> r) {
        if (!r.ok()) {
            throw new IllegalStateException("operação recusada: " + r.mensagem());
        }
        return r.valor();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static void titulo(String t) {
        System.out.println();
        System.out.println("== " + t);
    }

    private static void confere(String descricao, boolean condicao) {
        System.out.println("  [" + (condicao ? " ok " : "FALHOU") + "] " + descricao);
        if (condicao) {
            verificacoesOk++;
        } else {
            falhas.add(descricao);
        }
    }

    private static void aceita(String descricao, Resposta<?> r) {
        confere(descricao + " -> aceito" + (r.ok() ? "" : " (veio: " + r.mensagem() + ")"), r.ok());
    }

    private static void recusa(String descricao, Resposta<?> r) {
        confere(descricao + " -> recusado" + (r.ok() ? " (mas foi aceito!)" : ": \"" + r.mensagem() + "\""), !r.ok());
    }
}
