package sistdist.banco.controle;

import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ServicoDados;

/**
 * Acesso por RMI ao objeto "Dados" (coordenador do canal "Dados").
 *
 * <p>Quando o coordenador de dados cai, o novo coordenador se registra no
 * servidor de nomes com o mesmo nome. Por isso, em qualquer
 * {@link RemoteException} o stub guardado é descartado, o nome é buscado de
 * novo e a chamada é repetida. Repetir {@code transfere} ou {@code criaConta} é
 * seguro porque a camada de dados ignora um {@code idOperacao} já aplicado.
 */
final class AcessoDados {

    /** A camada de dados não respondeu depois de todas as tentativas. */
    static final class Indisponivel extends Exception {
        private static final long serialVersionUID = 1L;

        Indisponivel(Throwable causa) {
            super(causa);
        }
    }

    @FunctionalInterface
    interface Chamada<T> {
        T executa(ServicoDados dados) throws RemoteException;
    }

    private final int tentativas;
    private final long intervaloMs;
    private volatile ServicoDados stub;

    AcessoDados(int tentativas, long intervaloMs) {
        this.tentativas = tentativas;
        this.intervaloMs = intervaloMs;
    }

    <T> T chama(String descricao, Chamada<T> chamada) throws Indisponivel {
        Exception ultima = null;
        for (int i = 1; i <= tentativas; i++) {
            try {
                ServicoDados dados = stub;
                if (dados == null) {
                    dados = (ServicoDados) Configuracao.buscar(Configuracao.DADOS);
                    stub = dados;
                }
                return chamada.executa(dados);
            } catch (RemoteException | NotBoundException e) {
                stub = null;
                ultima = e;
                ServidorControle.log("dados não respondeu a " + descricao + " (tentativa " + i + "/"
                        + tentativas + "): " + e.getClass().getSimpleName());
                if (i < tentativas) {
                    try {
                        Thread.sleep(intervaloMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new Indisponivel(ie);
                    }
                }
            }
        }
        throw new Indisponivel(ultima);
    }
}
