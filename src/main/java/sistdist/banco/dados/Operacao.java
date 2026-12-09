package sistdist.banco.dados;

import java.io.Serializable;

public interface Operacao extends Serializable {
    String idOperacao();
    long instante();

    record Abertura (String idOperacao, long instante, long idConta, String nome, String senhaHash) implements Operacao {}

    record Transferencia (String idOperacao, long instante, long origem, long destino, long valorCentavos) implements Operacao {}
}
