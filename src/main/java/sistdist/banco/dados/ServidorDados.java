package sistdist.banco.dados;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.MergeView;
import org.jgroups.Message;
import org.jgroups.Receiver;
import org.jgroups.View;
import org.jgroups.blocks.MethodCall;
import org.jgroups.blocks.RequestOptions;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.blocks.RpcDispatcher;
import org.jgroups.util.Rsp;
import org.jgroups.util.RspList;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoDados;
import sistdist.banco.comum.Transacao;

public final class ServidorDados implements ServicoDados, Receiver {
    private static final long TEMPO = 10_000;
    private static final int QUORUM = Integer.getInteger("banco.quorum", 2);
    private static final String INICIANDO = "Sistema iniciando, aguarde as réplicas de dados";
    private static final Locale BR = Locale.forLanguageTag("pt-BR");
    private static ServidorDados instancia;

    private final String nome = "dados-" + Configuracao.replica();
    private final Path arquivo = Path.of("dados", nome + ".bin");
    private final ScheduledExecutorService tarefas = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService registro = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "dados-registro");
        t.setDaemon(true);
        return t;
    });
    private JChannel canal;
    private RpcDispatcher despachante;
    private ServicoDados stub;
    private volatile View view;
    private volatile boolean coordenador;
    private volatile boolean registrado;
    private volatile boolean pronto;
    private volatile boolean jaEstevePronta;
    private Estado estado;
    private final ArrayList<Operacao> pendentes = new ArrayList<>();

    public static void iniciar () throws Exception {
        instancia = new ServidorDados();
        instancia.inicia();
    }

    private void inicia () throws Exception {
        Configuracao.reservarReplica(nome);
        estado = carrega();
        stub = (ServicoDados) UnicastRemoteObject.exportObject(this, 0);
        canal = new JChannel(Configuracao.PILHA_JGROUPS).name(nome);
        despachante = new RpcDispatcher(canal, this);
        despachante.setReceiver(this);
        Runtime.getRuntime().addShutdownHook(new Thread(this::encerra));
        canal.connect(Configuracao.CANAL_DADOS);
        tarefas.scheduleWithFixedDelay(this::sincronizaEstadoDaReplica, 1, 1, TimeUnit.SECONDS);
        tarefas.scheduleWithFixedDelay(this::imprimeAuditoria, 5, 5, TimeUnit.SECONDS);
        registro.scheduleWithFixedDelay(this::confereRegistro, 5, 5, TimeUnit.SECONDS);
    }

    /** Se o servidor de nomes reiniciar, ele volta vazio: o coordenador se registra de novo. */
    private void confereRegistro () {
        if (!coordenador || !registrado) return;
        try {
            if (Configuracao.garantirRegistro(Configuracao.DADOS, stub)) log("Registro refeito como " + Configuracao.DADOS);
        }
        catch (Exception e) {
            log("Servidor de nomes indisponível: " + e.getMessage());
        }
    }

    private void encerra () {
        synchronized (this) {
            pronto = false;
        }
        log("Encerrando: saindo do grupo");
        canal.close();
        log("Canal fechado");
    }

    // composição do grupo ---------------------------------------------------------
    @Override
    public void viewAccepted (View nova) {
        boolean eraCoordenador = coordenador;
        View anterior = view;
        view = nova;
        coordenador = nova.getCoord().equals(canal.getAddress());
        log("view " + nova);
        boolean juncao = nova instanceof MergeView;
        boolean semCoordenador = anterior != null && !nova.containsMember(anterior.getCoord());
        if (juncao || semCoordenador) {
            synchronized (this) {
                pronto = false;
            }
        }
        if (coordenador && (!eraCoordenador || juncao)) registrado = false;
        if (coordenador && !pronto && !jaEstevePronta && nova.size() < QUORUM) log("aguardando " + QUORUM + " réplicas para comparar as versões");

        tarefas.execute(this::sincronizaEstadoDaReplica);
    }

    private void sincronizaEstadoDaReplica () {
        registraSeCoordenador();
        try {
            if (pronto) return;
            if (!coordenador) pedeAtualizacao();
            else if (jaEstevePronta || view.size() >= QUORUM) elegeEstadoMaisAtual();
        }
        catch (Exception e) {
            log("Sincronização filhou (" + e.getMessage() + "), nova tentativa em 1 s");
        }
    }

    private void registraSeCoordenador () {
        if (coordenador && !registrado) {
            try {
                Configuracao.registrar(Configuracao.DADOS, stub);
                registrado = true;
                log("Registrado como " + Configuracao.DADOS);
            }
            catch (Exception e) {
                log("Falha ao registrar no servidor de nomes: " + e.getMessage());
            }
        }
    }

    private void pedeAtualizacao () throws Exception {
        long v;
        long resumo;
        synchronized (this) {
            v = estado.versao();
            resumo = estado.resumo();
        }

        Object resposta = chamaGrupo(1, "sincroniza", new Class<?>[]{String.class, long.class, long.class}, nome, v, resumo);
        synchronized (this) {
            if (resposta instanceof byte[] bytes) {
                estado = desserializa(new ByteArrayInputStream(bytes));
                log("Recebeu o estado completo (versão " + estado.versao() + ")");
            }
            else if (resposta instanceof ArrayList<?> operacoes) {
                for (Object op : operacoes) {
                    estado.aplica((Operacao) op);
                }
                log("Recebeu " + operacoes.size() + " operações (versão " + v + " -> " + estado.versao() + ")");
            }
            else {
                return; // O coordenador ainda não está pronto
            }
            ficaPronta();
        }
    }

    private void ficaPronta () {
        for (Operacao op : pendentes) {
            estado.aplica(op);
        }
        if (!pendentes.isEmpty()) {
            log("Processou " + pendentes.size() + " escritas guardadas durante a sincronização");
        }
        pendentes.clear();
        salva();
        pronto = true;
        jaEstevePronta = true;
    }

    private void elegeEstadoMaisAtual () throws Exception {
        RspList<Long> versoes = despachante.callRemoteMethods(
                null,
                new MethodCall("versaoLocal", new Object[0], new Class<?>[0]),
                new RequestOptions(ResponseMode.GET_ALL, TEMPO).flags(Message.Flag.OOB)
        );
        Address maisAtual = canal.getAddress();
        long maior = versaoLocal();
        for (Map.Entry<Address, Rsp<Long>> e : versoes.entrySet()) {
            Long v = e.getValue().getValue();
            if (v != null && v > maior) {
                maior = v;
                maisAtual = e.getKey();
            }
        }
        log("Versões das réplicas: " + versoes.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().getValue()).toList() + " -> mais atual: " + maisAtual);
        if (!maisAtual.equals(canal.getAddress())) {
            canal.getState(maisAtual, TEMPO);
        }
        synchronized (this) {
            ficaPronta();
            log("Grupo liberado na versão " + estado.versao());
        }
    }

    @Override
    public void getState (OutputStream saida) throws Exception {
        byte[] bytes;
        synchronized (this) {
            bytes = serializa();
        }
        saida.write(bytes);
    }

    @Override
    public void setState (InputStream entrada) throws Exception {
        Estado recebido = desserializa(entrada);
        synchronized (this) {
            estado = recebido;
            salva();
        }
        log("Copiou o estado da réplica mais atual (versão " + recebido.versao() + ")");
    }

    // executados em cada réplica via RpcDispatcher ---------------------------------------------------------
    /** Pedido de sincronização, entregue na ordem total. Só o coordenador responde. */
    synchronized Object sincroniza (String quem, long v, long resumo) throws IOException {
        if (quem.equals(nome)) pendentes.clear();
        if (!coordenador) return null;
        if (!pronto) return Boolean.FALSE;

        ArrayList<Operacao> operacoes = estado.operacoesDepoisDe(v, resumo);
        if (operacoes != null) {
            log("Enviando " + operacoes.size() + " operações a " + quem + " (versão " + v + " -> " + estado.versao() + ")");
            return operacoes;
        }

        log("Enviando o estado completo a " + quem + "(versão " + estado.versao() + ")");
        return serializa();
    }

    synchronized long versaoLocal () {
        return estado.versao();
    }

    synchronized Resposta<Void> aplica (Operacao op) {
        if (!pronto) {
            pendentes.add(op);
            return null;
        }

        long antes = estado.versao();
        Resposta<Void> resultado = estado.aplica(op);
        if (estado.versao() != antes) {
            salva();
            imprimeAuditoria();
        }
        return resultado;
    }

    synchronized Resposta<Long> lerSaldo (long idConta) {
        return pronto ? estado.consultaSaldo(idConta) : null;
    }

    synchronized Resposta<ArrayList<Transacao>> lerExtrato (long idConta) {
        return pronto ? estado.consultaExtrato(idConta) : null;
    }

    synchronized ArrayList<ContaResumo> lerPesquisa (String trecho) {
        return pronto ? estado.pesquisaPorNome(trecho) : null;
    }

    synchronized Boolean lerCredenciais (long idConta, String senhaHash) {
        return pronto ? estado.confereCredenciais(idConta, senhaHash) : null;
    }
    synchronized Long lerMaiorId () {
        return pronto ? estado.maiorIdConta() : null;
    }

    synchronized Auditoria lerAuditoria () {
        return pronto ? estado.auditoria() : null;
    }

    // interface ServicoDados ---------------------------------------------------------
    @Override
    public boolean pronto () {
        return pronto;
    }

    @Override
    public long maiorIdConta () throws RemoteException {
        if (!pronto) {
            synchronized (this) {
                return estado.maiorIdConta();
            }
        }
        return this.<Long>chamaGrupo(1, "lerMaiorId", new Class<?>[0]);
    }

    @Override
    public Resposta<Void> criaConta (long idConta, String nome, String senhaHash, String idOperacao) throws RemoteException {
        return escreve(new Operacao.Abertura(idOperacao, System.currentTimeMillis(), idConta, nome, senhaHash));
    }

    @Override
    public Resposta<Void> transfere (long idOrigem, long idDestino, long valorCentavos, String idOperacao) throws RemoteException {
        return escreve(new Operacao.Transferencia(idOperacao, System.currentTimeMillis(), idOrigem, idDestino, valorCentavos));
    }

    private Resposta<Void> escreve (Operacao op) throws RemoteException {
        if (!pronto) throw new RemoteException(INICIANDO);
        if (op.idOperacao() == null) return Resposta.falha("Operação sem identificador.");
        // Com menos de QUORUM réplicas no grupo a escrita é recusada antes de ser aplicada.
        // Assim toda escrita confirmada está em pelo menos QUORUM réplicas, e um reinício
        // com QUORUM réplicas (2 * QUORUM > total) sempre inclui uma que a tem.
        if (view.size() < QUORUM) throw new RemoteException("Réplicas de dados insuficientes para gravar (" + view.size() + "/" + QUORUM + ")");

        return chamaGrupo(Math.max(maioria(), QUORUM), "aplica", new Class<?>[]{Operacao.class}, op);
    }

    @Override
    public boolean confereCredenciais (long idConta, String senhaHash) throws RemoteException {
        return pronto && this.<Boolean>chamaGrupo(1, "lerCredenciais", new Class<?>[]{long.class, String.class}, idConta, senhaHash);
    }

    @Override
    public Resposta<Long> consultaSaldo (long idConta) throws RemoteException {
        return pronto ? chamaGrupo(maioria(), "lerSaldo", new Class<?>[]{long.class}, idConta) : Resposta.falha(INICIANDO);
    }

    @Override
    public Resposta<ArrayList<Transacao>> consultaExtrato (long idConta) throws RemoteException {
        return pronto ? chamaGrupo(maioria(), "lerExtrato", new Class<?>[]{long.class}, idConta) : Resposta.falha(INICIANDO);
    }

    @Override
    public ArrayList<ContaResumo> pesquisaPorNome (String trecho) throws RemoteException {
        return pronto ? chamaGrupo(1, "lerPesquisa", new Class<?>[]{String.class}, trecho) : new ArrayList<>();
    }

    @Override
    public Auditoria auditoria () throws RemoteException {
        if (!pronto) {
            synchronized (this) {
                return estado.auditoria();
            }
        }
        return chamaGrupo(maioria(), "lerAuditoria", new Class<?>[0]);
    }

    /**
     * Multicast a todas as réplicas. Devolve o valor escolhido pelo filtro Maioria
     * ou lança RemoteException, para quem chamou repetir o pedido.
     */
    private <T> T chamaGrupo (int necessarios, String metodo, Class<?>[] tipos, Object... args) throws RemoteException {
        Maioria filtro = new Maioria(necessarios);
        try {
            despachante.callRemoteMethods(null, new MethodCall(metodo, args, tipos), new RequestOptions(ResponseMode.GET_ALL, TEMPO).rspFilter(filtro));
        }
        catch (Exception e) {
            throw new RemoteException("Falha na comunicação com as réplicas de dados", e);
        }

        Object resultado = filtro.resultado();
        if (resultado == null) throw new RemoteException("As réplicas de dados não chegaram a um acordo a tempo");

        return (T) resultado;
    }

    private int maioria () {
        return view.size() / 2 + 1;
    }

    // disco e auditoria ---------------------------------------------------------
    private Estado carrega () throws Exception {
        Files.createDirectories(arquivo.getParent());
        if (!Files.exists(arquivo)) {
            return new Estado();
        }

        try (InputStream entrada = Files.newInputStream(arquivo)) {
            Estado lido = desserializa(entrada);
            log("Estado lido do disco (versão " + lido.versao() + ")");
            return lido;
        }
    }

    private void salva () {
        try {
            Path temporario = arquivo.resolveSibling(arquivo.getFileName() + ".tmp");
            Files.write(temporario, serializa());
            Files.move(temporario, arquivo, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (IOException e) {
            log("Falha ao grava o estado em disco: " + e.getMessage());
        }
    }

    private byte[] serializa () throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream saida = new ObjectOutputStream(bytes)) {
            saida.writeObject(estado);
        }
        return bytes.toByteArray();
    }

    private static Estado desserializa (InputStream entrada) throws IOException, ClassNotFoundException {
        return (Estado) new ObjectInputStream(entrada).readObject();
    }

    private synchronized void imprimeAuditoria () {
        Auditoria a = estado.auditoria();
        log(
            String.format(
                BR,
                "versão %d | contas %d | montante R$ %,d,%02d | %s%s",
                estado.versao(), a.quantidadeContas(), a.montanteCentavos() / 100, a.montanteCentavos() % 100, a.consistente() ? "OK" : "DIVERGENTE", pronto ? "" : " | aguardando sincronização"
            )
        );
    }

    private void log (String texto) {
        System.out.println("[" + nome + "] " + texto);
    }
}
