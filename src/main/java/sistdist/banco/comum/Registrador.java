package sistdist.banco.comum;

import java.rmi.Remote;
import java.rmi.RemoteException;

public interface Registrador extends Remote {
    void registrar(String nome, Remote stub) throws RemoteException;
}
