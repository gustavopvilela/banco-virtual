package sistdist.banco.dados;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import sistdist.banco.comum.Transacao;

final class Conta implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    final long id;
    final String nome;
    final String senhaHash;
    long saldoCentavos;
    final ArrayList<Transacao> extrato = new ArrayList<>();

    Conta (long id, String nome, String senhaHash) {
        this.id = id;
        this.nome = nome;
        this.senhaHash = senhaHash;
    }
}
