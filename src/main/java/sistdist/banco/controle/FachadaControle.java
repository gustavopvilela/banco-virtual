package sistdist.banco.controle;

import java.util.ArrayList;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoControle;
import sistdist.banco.comum.Transacao;

/**
 * Objeto remoto (RMI) registrado como "Controle" pelo coordenador do canal.
 * Cada chamada é repassada a uma réplica sorteada do canal (balanceamento de
 * carga), e é o próprio coordenador quem devolve a resposta ao gateway.
 */
final class FachadaControle implements ServicoControle {

    private final ServidorControle servidor;

    FachadaControle(ServidorControle servidor) {
        this.servidor = servidor;
    }

    @Override
    public Resposta<Long> abreConta(String nome, String senha) {
        return servidor.repassa("atendeAbreConta", new Object[] {nome, senha},
                new Class<?>[] {String.class, String.class});
    }

    @Override
    public Resposta<String> autentica(long idConta, String senha) {
        return servidor.repassa("atendeAutentica", new Object[] {idConta, senha},
                new Class<?>[] {long.class, String.class});
    }

    @Override
    public Resposta<Void> encerraSessao(String token) {
        return servidor.repassa("atendeEncerraSessao", new Object[] {token}, new Class<?>[] {String.class});
    }

    @Override
    public Resposta<Long> consultaSaldo(String token) {
        return servidor.repassa("atendeConsultaSaldo", new Object[] {token}, new Class<?>[] {String.class});
    }

    @Override
    public Resposta<ArrayList<Transacao>> consultaExtrato(String token) {
        return servidor.repassa("atendeConsultaExtrato", new Object[] {token}, new Class<?>[] {String.class});
    }

    @Override
    public Resposta<ArrayList<ContaResumo>> pesquisaPorNome(String token, String trecho) {
        return servidor.repassa("atendePesquisaPorNome", new Object[] {token, trecho},
                new Class<?>[] {String.class, String.class});
    }

    @Override
    public Resposta<Void> realizaTransferencia(String token, long idDestino, long valorCentavos, String idOperacao) {
        return servidor.repassa("atendeTransferencia", new Object[] {token, idDestino, valorCentavos, idOperacao},
                new Class<?>[] {String.class, long.class, long.class, String.class});
    }

    @Override
    public Resposta<Auditoria> consultaAuditoria() {
        return servidor.repassa("atendeAuditoria", new Object[0], new Class<?>[0]);
    }
}
