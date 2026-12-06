package sistdist.banco.comum;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.ArrayList;

public interface ServicoDados extends Remote {
    boolean pronto() throws RemoteException;
    long maiorIdConta() throws RemoteException;

    Resposta<Void> criaConta(long idConta, String nome, String senhaHash, String idOperacao) throws RemoteException;
    boolean confereCredenciais(long idConta, String senhaHash) throws RemoteException;
    Resposta<Long> consultaSaldo(long idConta) throws RemoteException;
    Resposta<ArrayList<Transacao>> consultaExtrato(long idConta) throws RemoteException;
    ArrayList<ContaResumo> pesquisaPorNome(String trecho) throws RemoteException;
    Resposta<Void> transfere(long idOrigem, long idDestino, long valorCentavos, String idOperacao) throws RemoteException;
    Auditoria auditoria() throws RemoteException;
}
