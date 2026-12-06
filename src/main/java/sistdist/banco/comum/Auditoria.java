package sistdist.banco.comum;

import java.io.Serializable;

public record Auditoria(long montanteCentavos, int quantidadeContas) implements Serializable {

    public boolean consistente() {
        return montanteCentavos == quantidadeContas * Configuracao.SALDO_INICIAL_CENTAVOS;
    }
}
