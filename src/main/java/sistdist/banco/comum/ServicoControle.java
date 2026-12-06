package sistdist.banco.comum;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.ArrayList;

public interface ServicoControle extends Remote {
    Resposta<Long> abreConta(String nome, String senha) throws RemoteException;
    Resposta<String> autentica(long idConta, String senha) throws RemoteException;
    Resposta<Void> encerraSessao(String token) throws RemoteException;
    Resposta<Long> consultaSaldo(String token) throws RemoteException;
    Resposta<ArrayList<Transacao>> consultaExtrato(String token) throws RemoteException;
    Resposta<ArrayList<ContaResumo>> pesquisaPorNome(String token, String trecho) throws RemoteException;
    Resposta<Void> realizaTransferencia(String token, long idDestino, long valorCentavos,
                                        String idOperacao) throws RemoteException;
    Resposta<Auditoria> consultaAuditoria() throws RemoteException;
}
