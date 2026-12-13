package sistdist.banco.controle;

import java.util.ArrayList;

/**
 * Guarda o {@link EstadoControle} desta réplica e controla quando ele pode
 * receber atualizações.
 *
 * <p>Uma réplica só fica <em>sincronizada</em> depois de receber o estado do
 * grupo (do coordenador, ou da réplica mais atual no reinício com quórum).
 * Enquanto isso, as atualizações que chegam pelo canal ficam numa fila e são
 * aplicadas por cima do estado recebido; as que já estavam dentro dele são
 * descartadas pelo id. Assim nada se perde nem é aplicado duas vezes durante a
 * transferência de estado.
 *
 * <p>Cada mudança é gravada em disco na hora; além disso o servidor chama
 * {@link #gravaEmDisco()} periodicamente.
 */
final class EstadoReplicado {

    private final ArquivoDeEstado arquivo;
    private final ArrayList<Atualizacao> fila = new ArrayList<>();
    private EstadoControle estado;
    private boolean sincronizado;

    EstadoReplicado(ArquivoDeEstado arquivo) {
        this.arquivo = arquivo;
        this.estado = arquivo.carrega();
    }

    /** Chamado pelo canal (ordem total) a cada atualização entregue. */
    synchronized void recebe(Atualizacao a) {
        if (!sincronizado) {
            fila.add(a);
            return;
        }
        if (estado.aplica(a)) {
            arquivo.grava(estado.serializa());
        }
    }

    /**
     * Troca o estado local pelo estado recebido do grupo e aplica o que estava
     * na fila. Devolve quantas atualizações da fila eram novas.
     */
    synchronized int instala(EstadoControle recebido) {
        estado = recebido;
        int novas = 0;
        for (Atualizacao a : fila) {
            if (estado.aplica(a)) {
                novas++;
            }
        }
        fila.clear();
        sincronizado = true;
        arquivo.grava(estado.serializa());
        return novas;
    }

    /** O estado local (lido do disco) passa a valer como estado do grupo. */
    synchronized void assumeEstadoLocal() {
        instala(estado);
    }

    synchronized boolean sincronizado() {
        return sincronizado;
    }

    synchronized byte[] fotografia() {
        return estado.serializa();
    }

    synchronized Long contaDaSessao(String token) {
        return estado.contaDaSessao(token);
    }

    synchronized long versao() {
        return estado.versao();
    }

    synchronized long ultimoUid() {
        return estado.ultimoUid();
    }

    synchronized String resumo() {
        return estado.resumo();
    }

    /** Gravação periódica; só grava se a réplica já tem o estado do grupo. */
    synchronized void gravaEmDisco() {
        if (sincronizado) {
            arquivo.grava(estado.serializa());
        }
    }
}
