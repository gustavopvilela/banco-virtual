package sistdist.banco.controle;

import java.io.Serializable;
import java.util.UUID;

/**
 * Uma mudança no estado da camada de controle. Toda mudança é enviada por
 * multicast (com ordem total, via SEQUENCER) a todas as réplicas do canal
 * "Controle", que a aplicam na mesma sequência.
 *
 * <p>O {@code id} é único por atualização e permite descartar repetições: uma
 * réplica que acabou de receber o estado do coordenador pode ter na fila
 * atualizações que já estavam dentro desse estado.
 */
record Atualizacao(String id, Tipo tipo, String token, long valor) implements Serializable {

    enum Tipo {
        /** Login: guarda o par token -> conta ({@code valor} é o id da conta). */
        ABRE_SESSAO,
        /** Logout: remove o token. */
        ENCERRA_SESSAO,
        /** Novo UID de conta gerado pelo contador atômico ({@code valor} é o id). */
        NOVO_UID
    }

    static Atualizacao abreSessao(String token, long idConta) {
        return new Atualizacao(UUID.randomUUID().toString(), Tipo.ABRE_SESSAO, token, idConta);
    }

    static Atualizacao encerraSessao(String token) {
        return new Atualizacao(UUID.randomUUID().toString(), Tipo.ENCERRA_SESSAO, token, 0);
    }

    static Atualizacao novoUid(long idConta) {
        return new Atualizacao(UUID.randomUUID().toString(), Tipo.NOVO_UID, null, idConta);
    }
}
