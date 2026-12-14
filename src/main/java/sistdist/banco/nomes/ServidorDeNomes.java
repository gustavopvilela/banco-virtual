package sistdist.banco.nomes;

import java.rmi.Remote;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.Rede;
import sistdist.banco.comum.Registrador;

public final class ServidorDeNomes implements Registrador {

    private static Registry registro;
    private static ServidorDeNomes servico;

    @Override
    public void registrar(String nome, Remote stub) throws java.rmi.RemoteException {
        registro.rebind(nome, stub);
        System.out.println("[nomes] " + nome + " -> " + stub);
    }

    public static void iniciar() throws Exception {
        registro = LocateRegistry.createRegistry(Configuracao.PORTA_NOMES);
        servico = new ServidorDeNomes();
        registro.rebind(Configuracao.REGISTRADOR, UnicastRemoteObject.exportObject(servico, 0));
        Rede.responderDescoberta();
        System.out.println("[nomes] servidor de nomes na porta " + Configuracao.PORTA_NOMES
                + "; respondendo à descoberta em " + Rede.GRUPO_DESCOBERTA + ":" + Rede.PORTA_DESCOBERTA);
    }
}
