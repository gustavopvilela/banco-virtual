package sistdist.banco.comum;

import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;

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

    public static String hostNomes() {
        return System.getProperty("banco.nomes", "localhost");
    }

    public static String replica() {
        return System.getProperty("banco.replica", "1");
    }

    public static Remote buscar(String nome) throws RemoteException, NotBoundException {
        return LocateRegistry.getRegistry(hostNomes(), PORTA_NOMES).lookup(nome);
    }

    public static void registrar(String nome, Remote stub) throws RemoteException, NotBoundException {
        ((Registrador) buscar(REGISTRADOR)).registrar(nome, stub);
    }
}
