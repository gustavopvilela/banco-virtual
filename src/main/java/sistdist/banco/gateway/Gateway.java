package sistdist.banco.gateway;

import org.jgroups.Address;
import org.jgroups.JChannel;
import org.jgroups.Receiver;
import org.jgroups.View;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoBanco;
import sistdist.banco.comum.ServicoControle;
import sistdist.banco.comum.Transacao;

import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

public class Gateway implements ServicoBanco, Receiver {

    private final JChannel canal;
    private ServicoBanco stubProprio;
    private volatile ServicoControle controle;
    private volatile boolean souCoordenador;

    /**
     * Tentativas de falar com o "Controle", 1 s entre elas. Precisa cobrir a troca de
     * coordenador do controle (cerca de 2 s); com só 2 tentativas o gateway respondia
     * "indisponível" para transferências que tinham sido feitas.
     */
    private static final int TENTATIVAS_CONTROLE = 10;

    public Gateway() throws Exception {
        this.canal = new JChannel(Configuracao.PILHA_JGROUPS);
        this.canal.setName("gateway-" + Configuracao.replica());
        this.canal.setReceiver(this);
        this.souCoordenador = false;
    }

    public static void iniciar() throws Exception {
        Gateway gateway = new Gateway();
        gateway.executar();
    }

    private void executar() throws Exception {
        CountDownLatch manterVivo = new CountDownLatch(1);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            canal.close();
            manterVivo.countDown();
        }));

        System.out.println("[gateway-" + Configuracao.replica() + "] Conectando ao canal "
                + Configuracao.CANAL_GATEWAY + "...");
        canal.connect(Configuracao.CANAL_GATEWAY);

        Thread conferencia = new Thread(this::conferirRegistro, "gateway-confere-registro");
        conferencia.setDaemon(true);
        conferencia.start();

        // Mantém o processo ativo (inclusive quando estiver como réplica reserva)
        manterVivo.await();
    }

    @Override
    public void viewAccepted(View novaView) {
        List<Address> membros = novaView.getMembers();
        System.out.println("[gateway-" + Configuracao.replica() + "] Nova view: " + membros);

        if (membros.isEmpty()) {
            return;
        }

        boolean ehCoordenadorAgora = membros.get(0).equals(canal.getAddress());

        if (ehCoordenadorAgora && !souCoordenador) {
            souCoordenador = true;
            System.out.println("[gateway-" + Configuracao.replica()
                    + "] Assumi como COORDENADOR. Registrando serviço '" + Configuracao.BANCO + "'...");
            // Dispara o registro RMI fora da thread do viewAccepted
            Thread t = new Thread(this::registrarComoBanco, "registro-gateway");
            t.start();
        } else if (!ehCoordenadorAgora) {
            souCoordenador = false;
            System.out.println("[gateway-" + Configuracao.replica()
                    + "] Atuando como réplica reserva. Coordenador atual: " + membros.get(0));
        }
    }

    private void registrarComoBanco() {
        while (souCoordenador) {
            try {
                synchronized (this) {
                    if (stubProprio == null) {
                        stubProprio = (ServicoBanco) UnicastRemoteObject.exportObject(this, 0);
                    }
                }
                Configuracao.registrar(Configuracao.BANCO, stubProprio);
                System.out.println("[gateway-" + Configuracao.replica()
                        + "] Registrado no servidor de nomes como '" + Configuracao.BANCO + "'.");
                return;
            } catch (Exception e) {
                System.err.println("[gateway-" + Configuracao.replica()
                        + "] Falha ao registrar '" + Configuracao.BANCO + "': " + e.getMessage()
                        + ". Tentando novamente em 1s...");
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Se o servidor de nomes reiniciar, ele volta vazio: o coordenador se registra de novo. */
    private void conferirRegistro() {
        while (true) {
            try {
                Thread.sleep(5000);
                ServicoBanco stub;
                synchronized (this) {
                    stub = stubProprio;
                }
                if (souCoordenador && stub != null && Configuracao.garantirRegistro(Configuracao.BANCO, stub)) {
                    System.out.println("[gateway-" + Configuracao.replica() + "] Registro refeito como '"
                            + Configuracao.BANCO + "'.");
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                // servidor de nomes fora do ar: tenta na próxima volta
            }
        }
    }

    private synchronized ServicoControle obterControle(boolean forcarNovaBusca)
            throws RemoteException, NotBoundException {
        if (forcarNovaBusca || controle == null) {
            controle = (ServicoControle) Configuracao.buscar(Configuracao.CONTROLE);
        }
        return controle;
    }

    @FunctionalInterface
    private interface ChamadaControle<T> {
        Resposta<T> executar(ServicoControle servico) throws RemoteException;
    }

    private <T> Resposta<T> repassarAoControle(ChamadaControle<T> chamada) {
        // Tentativa 0 usa o stub atual; as seguintes fazem novo lookup após falha.
        // Repetir é seguro: a transferência leva o mesmo idOperacao em todas as tentativas.
        for (int tentativa = 0; tentativa < TENTATIVAS_CONTROLE; tentativa++) {
            boolean forcarBusca = (tentativa > 0);
            try {
                ServicoControle servico = obterControle(forcarBusca);
                return chamada.executar(servico);
            } catch (RemoteException | NotBoundException e) {
                System.err.println("[gateway-" + Configuracao.replica()
                        + "] Erro ao contatar '" + Configuracao.CONTROLE + "' (tentativa "
                        + (tentativa + 1) + "): " + e.getMessage());
                controle = null;
                if (tentativa < TENTATIVAS_CONTROLE - 1) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        return Resposta.falha("Camada de controle indisponível no momento. Tente novamente.");
    }

    @Override
    public Resposta<Long> requisitaAberturaDeConta(String nome, String senha) throws RemoteException {
        return repassarAoControle(c -> c.abreConta(nome, senha));
    }

    @Override
    public Resposta<String> requisitaLogin(long idConta, String senha) throws RemoteException {
        return repassarAoControle(c -> c.autentica(idConta, senha));
    }

    @Override
    public Resposta<Void> requisitaLogout(String token) throws RemoteException {
        return repassarAoControle(c -> c.encerraSessao(token));
    }

    @Override
    public Resposta<Long> requisitaSaldo(String token) throws RemoteException {
        return repassarAoControle(c -> c.consultaSaldo(token));
    }

    @Override
    public Resposta<ArrayList<Transacao>> requisitaExtrato(String token) throws RemoteException {
        return repassarAoControle(c -> c.consultaExtrato(token));
    }

    @Override
    public Resposta<ArrayList<ContaResumo>> requisitaPesquisaPorNome(String token, String trecho)
            throws RemoteException {
        return repassarAoControle(c -> c.pesquisaPorNome(token, trecho));
    }

    @Override
    public Resposta<Void> requisitaTransferencia(String token, long idDestino, long valorCentavos,
                                                 String idOperacao) throws RemoteException {
        return repassarAoControle(c -> c.realizaTransferencia(token, idDestino, valorCentavos, idOperacao));
    }

    @Override
    public Resposta<Auditoria> requisitaAuditoria() throws RemoteException {
        return repassarAoControle(ServicoControle::consultaAuditoria);
    }
}