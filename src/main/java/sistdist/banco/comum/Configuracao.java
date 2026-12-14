package sistdist.banco.comum;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.ArrayList;
import java.util.List;

public final class Configuracao {

    public static final int PORTA_NOMES = 1099;
    public static final String BANCO = "Banco";
    public static final String CONTROLE = "Controle";
    public static final String DADOS = "Dados";
    public static final String REGISTRADOR = "Registrador";

    public static final String PILHA_JGROUPS = "banco-jgroups.xml";
    public static final String CANAL_GATEWAY = "Gateway";
    public static final String CANAL_CONTROLE = "Controle";
    public static final String CANAL_DADOS = "Dados";

    public static final long SALDO_INICIAL_CENTAVOS = 100_000L;

    private Configuracao() {}

    /** Endereço do servidor de nomes, para mensagens (ver {@link Rede#localizarServidorDeNomes()}). */
    public static String hostNomes() {
        return Rede.servidorDeNomesConhecido();
    }

    public static String replica() {
        return System.getProperty("banco.replica", "1");
    }

    /** Registro RMI do servidor de nomes, cujo endereço é descoberto por multicast. */
    private static Registry registroDeNomes() throws RemoteException {
        return LocateRegistry.getRegistry(Rede.localizarServidorDeNomes(), PORTA_NOMES);
    }

    public static Remote buscar(String nome) throws RemoteException, NotBoundException {
        try {
            return registroDeNomes().lookup(nome);
        } catch (RemoteException e) {
            Rede.esquecerServidorDeNomes();
            throw e;
        }
    }

    public static void registrar(String nome, Remote stub) throws RemoteException, NotBoundException {
        ((Registrador) buscar(REGISTRADOR)).registrar(nome, stub);
    }

    /**
     * Confere se o nome aponta para este stub e refaz o registro se não apontar
     * (por exemplo, depois que o servidor de nomes foi reiniciado e voltou vazio).
     * Devolve true se precisou registrar.
     */
    public static boolean garantirRegistro(String nome, Remote stub) throws RemoteException, NotBoundException {
        try {
            Registry registro = registroDeNomes();
            try {
                if (stub.equals(registro.lookup(nome))) {
                    return false;
                }
            } catch (NotBoundException e) {
                // nome ausente: registra abaixo
            }
            ((Registrador) registro.lookup(REGISTRADOR)).registrar(nome, stub);
            return true;
        } catch (RemoteException e) {
            Rede.esquecerServidorDeNomes();
            throw e;
        }
    }

    private static final List<FileLock> RESERVAS = new ArrayList<>();

    /**
     * Impede que dois processos usem a mesma réplica (e o mesmo arquivo de estado)
     * na mesma pasta, o que acontece quando se esquece de definir REPLICA.
     */
    public static synchronized void reservarReplica(String nome) {
        try {
            Files.createDirectories(Path.of("dados"));
            FileChannel canal = FileChannel.open(Path.of("dados", nome + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock trava = canal.tryLock();
            if (trava == null) {
                throw new OverlappingFileLockException();
            }
            RESERVAS.add(trava);
        } catch (OverlappingFileLockException | IOException e) {
            System.err.println("Já existe um processo usando a réplica \"" + nome + "\" nesta pasta."
                    + " Inicie cada réplica com um número diferente: REPLICA=<número> ./banco.sh "
                    + nome.substring(0, nome.indexOf('-')));
            System.exit(1);
        }
    }
}
