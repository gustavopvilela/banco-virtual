package sistdist.banco.comum;

import java.io.Serializable;

public record Transacao(String idOperacao, long instante, Tipo tipo, long contraparte,
                        long valorCentavos, long saldoAposCentavos) implements Serializable {

    public enum Tipo { ABERTURA, ENVIO, RECEBIMENTO }
}
