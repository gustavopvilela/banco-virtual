package sistdist.banco.comum;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.ArrayList;

public interface ServicoBanco extends Remote {
    Resposta<Long> requisitaAberturaDeConta(String nome, String senha) throws RemoteException;
    Resposta<String> requisitaLogin(long idConta, String senha) throws RemoteException;
    Resposta<Void> requisitaLogout(String token) throws RemoteException;
    Resposta<Long> requisitaSaldo(String token) throws RemoteException;
    Resposta<ArrayList<Transacao>> requisitaExtrato(String token) throws RemoteException;
    Resposta<ArrayList<ContaResumo>> requisitaPesquisaPorNome(String token, String trecho) throws RemoteException;
    Resposta<Void> requisitaTransferencia(String token, long idDestino, long valorCentavos,
                                          String idOperacao) throws RemoteException;
    Resposta<Auditoria> requisitaAuditoria() throws RemoteException;
}
