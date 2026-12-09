package sistdist.banco.dados;

import java.util.HashMap;
import java.util.Map;
import org.jgroups.Address;
import org.jgroups.blocks.RspFilter;

/**
 * Filtro de respostas de uma chamada ao grupo. A chamada termina assim que algum valor
 * (não nulo) chega a {@code necessarios} votos iguais. Sem isso não há acordo, mesmo que a
 * chamada termine antes porque réplicas saíram do grupo ou o tempo esgotou.
 */
final class Maioria implements RspFilter {
    private final int necessarios;
    private final Map<Object, Integer> votos = new HashMap<>();
    private Object vencedor;

    Maioria (int necessarios) {
        this.necessarios = necessarios;
    }

    @Override
    public synchronized boolean isAcceptable (Object resposta, Address remetente) {
        if (resposta != null && !(resposta instanceof Throwable) && vencedor == null && votos.merge(resposta, 1, Integer::sum) >= necessarios) {
            vencedor = resposta;
        }
        return true;
    }

    @Override
    public synchronized boolean needMoreResponses () {
        return vencedor == null;
    }

    synchronized Object resultado () {
        return vencedor;
    }
}
