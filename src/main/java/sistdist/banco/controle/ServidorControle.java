package sistdist.banco.controle;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.rmi.Remote;
import java.rmi.server.UnicastRemoteObject;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.Message;
import org.jgroups.Receiver;
import org.jgroups.View;
import org.jgroups.blocks.MethodCall;
import org.jgroups.blocks.RequestOptions;
import org.jgroups.blocks.ResponseMode;
import org.jgroups.blocks.RpcDispatcher;
import org.jgroups.blocks.atomic.CounterService;
import org.jgroups.blocks.atomic.SyncCounter;
import org.jgroups.blocks.locking.LockService;
import org.jgroups.util.Rsp;
import org.jgroups.util.RspList;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.Transacao;

/**
 * Réplica da camada de controle (Parte B). Processo iniciado por
 * {@code ./banco.sh controle}.
 *
 * <ul>
 *   <li>Entra no canal JGroups "Controle"; o coordenador (posição 0 da view)
 *       exporta {@link FachadaControle} e se registra como "Controle" no
 *       servidor de nomes, refazendo o registro sempre que a posição 0 muda.</li>
 *   <li>O coordenador sorteia uma réplica para atender cada pedido
 *       (balanceamento) e devolve a resposta ao gateway.</li>
 *   <li>Sessões e último UID são replicados por multicast com ordem total,
 *       transferidos a réplicas novas ({@code getState}/{@code setState}) e
 *       gravados em disco.</li>
 *   <li>Depois de um reinício total, o coordenador espera {@code banco.quorum}
 *       réplicas, compara as versões e espalha o estado mais atual antes de
 *       liberar o atendimento.</li>
 * </ul>
 *
 * <p>Os métodos {@code public} {@code rpc*} e {@code atende*} são chamados
 * pelo {@link RpcDispatcher} a partir de outras réplicas do canal.
 */
public final class ServidorControle implements Receiver {

    private static final String ROTULO = "controle-" + Configuracao.replica();
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    /** Tempo máximo de uma operação repassada a uma réplica. */
    private static final long TEMPO_REPASSE_MS = 30_000;
    /** Tempo máximo das chamadas de replicação (multicast). */
    private static final long TEMPO_REPLICACAO_MS = 10_000;
    /** Tempo máximo de uma transferência de estado. */
    private static final long TEMPO_ESTADO_MS = 15_000;
    /** Intervalo da gravação periódica em disco. */
    private static final long INTERVALO_GRAVACAO_S = 5;

    /** Referência estática para o objeto não ser coletado. */
    private static ServidorControle instancia;

    private final int quorum = Integer.getInteger("banco.quorum", 2);
    private final ArquivoDeEstado arquivo = new ArquivoDeEstado(Configuracao.replica());
    private final EstadoReplicado estado = new EstadoReplicado(arquivo);
    private final AcessoDados dados = new AcessoDados(6, 1000);
    private final FachadaControle fachada = new FachadaControle(this);

    private final ScheduledExecutorService tarefas = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "controle-tarefas");
        t.setDaemon(true);
        return t;
    });
    private final CountDownLatch conectado = new CountDownLatch(1);
    private final Object monitorVisao = new Object();

    private JChannel canal;
    private RpcDispatcher despachante;
    private CounterService servicoContador;
    private SyncCounter contador;
    private OperacoesControle operacoes;
    private Remote stubFachada;

    private volatile View visao;
    /** O grupo já escolheu o estado mais atual e pode atender clientes. */
    private volatile boolean pronto;
    /** Este processo já assumiu a coordenação (exportou e registrou a fachada). */
    private boolean souCoordenador;

    private ServidorControle() {}

    /** Ponto de entrada chamado pelo {@code Main} por reflexão. */
    public static void iniciar() throws Exception {
        instancia = new ServidorControle();
        instancia.executa();
    }

    @SuppressWarnings("deprecation")
    private void executa() throws Exception {
        Configuracao.reservarReplica(ROTULO);
        log("iniciando; estado lido de " + arquivo.caminho() + ": " + estado.resumo()
                + "; quórum de reinício = " + quorum);

        canal = new JChannel(Configuracao.PILHA_JGROUPS);
        canal.setName(ROTULO);
        despachante = new RpcDispatcher(canal, this);
        despachante.setReceiver(this);
        servicoContador = new CounterService(canal);
        LockService servicoTravas = new LockService(canal);
        long esperaTravaMs = Long.getLong("banco.trava_ms", 10_000);
        operacoes = new OperacoesControle(this, estado, dados, new TravasContas(servicoTravas, esperaTravaMs));

        Runtime.getRuntime().addShutdownHook(new Thread(this::encerra, "controle-encerra"));

        canal.connect(Configuracao.CANAL_CONTROLE);
        conectado.countDown();
        log("conectado ao canal \"" + Configuracao.CANAL_CONTROLE + "\" como " + canal.getAddress());

        tarefas.scheduleWithFixedDelay(estado::gravaEmDisco, INTERVALO_GRAVACAO_S, INTERVALO_GRAVACAO_S,
                TimeUnit.SECONDS);
        Thread conferencia = new Thread(this::confereRegistro, "controle-confere-registro");
        conferencia.setDaemon(true);
        conferencia.start();

        new CountDownLatch(1).await(); // o processo fica vivo até Ctrl+C ou kill
    }

    private void encerra() {
        log("encerrando: gravando estado e saindo do canal");
        estado.gravaEmDisco();
        if (canal != null) {
            canal.close();
        }
    }

    // ==================================================================
    // Composição do grupo
    // ==================================================================

    @Override
    public void viewAccepted(View novaVisao) {
        visao = novaVisao;
        log("view " + novaVisao.getViewId().getId() + ": " + novaVisao.getMembers()
                + " (coordenador " + novaVisao.getCoord() + ")");
        synchronized (monitorVisao) {
            monitorVisao.notifyAll();
        }
        // Nada de rede dentro de viewAccepted: o trabalho vai para outra thread.
        tarefas.execute(this::sincronizaEstadoDaReplica);
    }

    /**
     * Chamado (em outra thread) a cada mudança de view. Decide o que esta
     * réplica precisa fazer para ficar com o estado do grupo:
     * <ul>
     *   <li>se virou coordenadora, registra-se como "Controle";</li>
     *   <li>se é coordenadora de um grupo que ainda não está pronto (reinício
     *       do zero), faz a rodada de quórum;</li>
     *   <li>se entrou num grupo pronto, pede o estado ao coordenador.</li>
     * </ul>
     */
    void sincronizaEstadoDaReplica() {
        try {
            conectado.await();
            View v = visao;
            boolean coordenador = canal.getAddress().equals(v.getCoord());
            if (coordenador && !souCoordenador) {
                souCoordenador = true;
                log("assumi a coordenação do canal");
                new Thread(this::registraNoServidorDeNomes, "controle-registro").start();
            }
            if (coordenador && !pronto) {
                rodadaDeQuorum();
            } else if (!coordenador && !estado.sincronizado()) {
                pedeEstadoAoCoordenador();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log("falha ao sincronizar o estado (" + e + "); tentando de novo em 2 s");
            tarefas.schedule(this::sincronizaEstadoDaReplica, 2, TimeUnit.SECONDS);
        }
    }

    /** Réplica nova ou que volta: recebe o estado do coordenador, se o grupo já está pronto. */
    private void pedeEstadoAoCoordenador() throws Exception {
        Address coordenador = visao.getCoord();
        Boolean grupoPronto = despachante.callRemoteMethod(coordenador,
                new MethodCall("rpcEstaPronto", new Object[0], new Class<?>[0]),
                new RequestOptions(ResponseMode.GET_FIRST, 5000));
        if (!Boolean.TRUE.equals(grupoPronto)) {
            log("grupo em formação; aguardando o coordenador comparar as versões");
            return;
        }
        canal.getState(null, TEMPO_ESTADO_MS); // chama setState com o estado do coordenador
        pronto = true;
        log("estado recebido do coordenador: " + estado.resumo());
    }

    /**
     * Reinício do zero: espera {@code quorum} réplicas, pergunta a versão de
     * cada uma, copia o estado da mais atual e o espalha a todas antes de
     * liberar o atendimento.
     */
    private void rodadaDeQuorum() throws Exception {
        long ultimoAviso = 0;
        while (true) {
            View v = visao;
            if (!canal.getAddress().equals(v.getCoord())) {
                return; // deixou de ser coordenador; o novo faz a rodada
            }
            if (v.size() >= quorum) {
                break;
            }
            if (System.currentTimeMillis() - ultimoAviso > 5000) {
                log("aguardando quórum para liberar o sistema: " + v.size() + "/" + quorum + " réplicas");
                ultimoAviso = System.currentTimeMillis();
            }
            synchronized (monitorVisao) {
                monitorVisao.wait(1000);
            }
        }

        RspList<Long> versoes = despachante.callRemoteMethods(null,
                new MethodCall("rpcVersao", new Object[0], new Class<?>[0]),
                new RequestOptions(ResponseMode.GET_ALL, 5000));
        Address maisAtual = canal.getAddress();
        long maiorVersao = estado.versao();
        StringBuilder tabela = new StringBuilder();
        for (Map.Entry<Address, Rsp<Long>> e : versoes.entrySet()) {
            Rsp<Long> r = e.getValue();
            if (!r.wasReceived() || r.hasException() || r.getValue() == null) {
                continue;
            }
            tabela.append(' ').append(e.getKey()).append('=').append(r.getValue());
            if (r.getValue() > maiorVersao) {
                maiorVersao = r.getValue();
                maisAtual = e.getKey();
            }
        }
        log("quórum atingido; versões:" + tabela + "; mais atual: " + maisAtual);

        if (maisAtual.equals(canal.getAddress())) {
            estado.assumeEstadoLocal();
        } else {
            canal.getState(maisAtual, TEMPO_ESTADO_MS); // setState instala o estado da réplica mais atual
        }
        byte[] foto = estado.fotografia();
        pronto = true;
        despachante.callRemoteMethods(null,
                new MethodCall("rpcInstalaEstado", new Object[] {foto}, new Class<?>[] {byte[].class}),
                new RequestOptions(ResponseMode.GET_ALL, TEMPO_ESTADO_MS));
        ajustaContador();
        log("grupo pronto com " + estado.resumo() + "; login liberado");
    }

    /**
     * O valor do COUNTER fica só na memória das réplicas de controle. Depois
     * de um reinício total ele recomeça do zero, então é avançado para o maior
     * UID conhecido (o salvo em disco e o maior id da camada de dados).
     */
    private void ajustaContador() {
        long alvo = estado.ultimoUid();
        try {
            if (dados.chama("pronto", d -> d.pronto())) {
                alvo = Math.max(alvo, dados.chama("maiorIdConta", d -> d.maiorIdConta()));
            }
        } catch (AcessoDados.Indisponivel e) {
            log("camada de dados indisponível; contador ajustado só pelo UID salvo em disco");
        }
        try {
            SyncCounter c = contador();
            if (c.get() < alvo) {
                c.set(alvo);
            }
            log("contador de UIDs em " + c.get());
        } catch (Exception e) {
            log("não foi possível ajustar o contador agora (" + e + "); será conferido na próxima abertura");
        }
    }

    private void registraNoServidorDeNomes() {
        try {
            synchronized (this) {
                if (stubFachada == null) {
                    stubFachada = UnicastRemoteObject.exportObject(fachada, 0);
                }
            }
        } catch (Exception e) {
            log("falha ao exportar o objeto remoto: " + e);
            return;
        }
        for (int tentativa = 1; ; tentativa++) {
            try {
                Configuracao.registrar(Configuracao.CONTROLE, stubFachada);
                log("registrado como \"" + Configuracao.CONTROLE + "\" no servidor de nomes ("
                        + Configuracao.hostNomes() + ")");
                return;
            } catch (Exception e) {
                if (tentativa == 1 || tentativa % 15 == 0) {
                    log("servidor de nomes indisponível (" + e.getClass().getSimpleName()
                            + "); tentando de novo a cada 2 s");
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /** Se o servidor de nomes reiniciar, ele volta vazio: o coordenador se registra de novo. */
    private void confereRegistro() {
        while (true) {
            try {
                Thread.sleep(5000);
                Remote stub;
                synchronized (this) {
                    stub = stubFachada;
                }
                View v = visao;
                if (stub != null && v != null && canal.getAddress().equals(v.getCoord())
                        && Configuracao.garantirRegistro(Configuracao.CONTROLE, stub)) {
                    log("registro refeito como \"" + Configuracao.CONTROLE + "\" no servidor de nomes");
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                // servidor de nomes fora do ar: tenta na próxima volta
            }
        }
    }

    // ==================================================================
    // Transferência de estado (STATE_TRANSFER)
    // ==================================================================

    @Override
    public void getState(OutputStream saida) throws Exception {
        byte[] foto = estado.fotografia();
        DataOutputStream out = new DataOutputStream(saida);
        out.writeInt(foto.length);
        out.write(foto);
        out.flush();
        log("estado enviado a uma réplica (" + estado.resumo() + ")");
    }

    @Override
    public void setState(InputStream entrada) throws Exception {
        DataInputStream in = new DataInputStream(entrada);
        byte[] foto = new byte[in.readInt()];
        in.readFully(foto);
        int novas = estado.instala(EstadoControle.desserializa(foto));
        log("estado instalado (" + estado.resumo() + "; " + novas + " atualizações da fila aplicadas)");
    }

    // ==================================================================
    // Replicação entre as réplicas de controle
    // ==================================================================

    /**
     * Envia a atualização por multicast a todas as réplicas, inclusive esta.
     * Sem a flag OOB, a mensagem passa pelo SEQUENCER e é entregue na mesma
     * ordem em todas.
     */
    void replica(Atualizacao a) throws Exception {
        despachante.callRemoteMethods(null,
                new MethodCall("rpcAplica", new Object[] {a}, new Class<?>[] {Atualizacao.class}),
                new RequestOptions(ResponseMode.GET_ALL, TEMPO_REPLICACAO_MS));
    }

    synchronized SyncCounter contador() throws Exception {
        if (contador == null) {
            contador = servicoContador.getOrCreateSyncCounter("contas", 0);
        }
        return contador;
    }

    public void rpcAplica(Atualizacao a) {
        estado.recebe(a);
    }

    public long rpcVersao() {
        return estado.versao();
    }

    public boolean rpcEstaPronto() {
        return pronto;
    }

    public void rpcInstalaEstado(byte[] foto) throws Exception {
        estado.instala(EstadoControle.desserializa(foto));
        pronto = true;
        log("estado do grupo instalado: " + estado.resumo());
    }

    // ==================================================================
    // Balanceamento: o coordenador sorteia quem atende
    // ==================================================================

    /**
     * Executado no coordenador, a partir da {@link FachadaControle}. Sorteia
     * uma réplica da view (ele mesmo incluído) e repassa o pedido com a flag
     * OOB, que não precisa de ordem. Se a réplica sorteada cair ou ainda não
     * tiver o estado, tenta outra.
     */
    @SuppressWarnings("unchecked")
    <T> Resposta<T> repassa(String metodo, Object[] args, Class<?>[] tipos) {
        boolean auditoria = "atendeAuditoria".equals(metodo);
        if (!pronto && !auditoria) {
            return Resposta.falha("Sistema iniciando, aguarde as réplicas de controle");
        }
        List<Address> membros = new ArrayList<>(visao.getMembers());
        Collections.shuffle(membros);
        if (auditoria && !pronto) {
            membros = List.of(canal.getAddress());
        }
        RequestOptions opcoes = new RequestOptions(ResponseMode.GET_FIRST, TEMPO_REPASSE_MS)
                .flags(Message.Flag.OOB);
        for (Address alvo : membros) {
            try {
                MethodCall chamada = new MethodCall(metodo, args, tipos);
                if (alvo.equals(canal.getAddress())) {
                    // Sorteou a si mesmo: executa direto, nesta thread do RMI. Mandar a
                    // chamada para si pelo canal faria o método rodar numa thread de
                    // entrega do JGroups, que ficaria bloqueada esperando a trava, e
                    // a resposta da trava (mensagem para si mesmo) ficaria presa atrás dela.
                    return (Resposta<T>) chamada.invoke(this);
                }
                return (Resposta<T>) despachante.callRemoteMethod(alvo, chamada, opcoes);
            } catch (Exception e) {
                log("réplica " + alvo + " não atendeu " + metodo + " (" + e.getClass().getSimpleName()
                        + "); tentando outra");
            }
        }
        return Resposta.falha("Camada de controle indisponível, tente novamente");
    }

    private void exigeEstado(String operacao) {
        if (!estado.sincronizado()) {
            throw new IllegalStateException("réplica " + ROTULO + " ainda não recebeu o estado do grupo");
        }
        log("atendendo " + operacao + " (repassado pelo coordenador)");
    }

    public Resposta<Long> atendeAbreConta(String nome, String senha) {
        exigeEstado("abreConta");
        return operacoes.abreConta(nome, senha);
    }

    public Resposta<String> atendeAutentica(long idConta, String senha) {
        exigeEstado("autentica");
        return operacoes.autentica(idConta, senha);
    }

    public Resposta<Void> atendeEncerraSessao(String token) {
        exigeEstado("encerraSessao");
        return operacoes.encerraSessao(token);
    }

    public Resposta<Long> atendeConsultaSaldo(String token) {
        exigeEstado("consultaSaldo");
        return operacoes.consultaSaldo(token);
    }

    public Resposta<ArrayList<Transacao>> atendeConsultaExtrato(String token) {
        exigeEstado("consultaExtrato");
        return operacoes.consultaExtrato(token);
    }

    public Resposta<ArrayList<ContaResumo>> atendePesquisaPorNome(String token, String trecho) {
        exigeEstado("pesquisaPorNome");
        return operacoes.pesquisaPorNome(token, trecho);
    }

    public Resposta<Void> atendeTransferencia(String token, long idDestino, long valorCentavos, String idOperacao) {
        exigeEstado("realizaTransferencia");
        return operacoes.realizaTransferencia(token, idDestino, valorCentavos, idOperacao);
    }

    public Resposta<Auditoria> atendeAuditoria() {
        // A auditoria não usa o estado do controle; vale até antes do grupo ficar pronto.
        return operacoes.consultaAuditoria();
    }

    // ==================================================================

    static void log(String mensagem) {
        System.out.println(LocalTime.now().format(HORA) + " [" + ROTULO + "] " + mensagem);
    }
}
