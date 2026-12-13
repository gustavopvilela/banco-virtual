package sistdist.banco.controle;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import org.jgroups.blocks.locking.LockService;

/**
 * Trava distribuída das duas contas de uma transferência, sobre o protocolo
 * CENTRAL_LOCK2 (o coordenador do canal "Controle" guarda a tabela de travas).
 *
 * <p>Para não haver deadlock, as duas travas são sempre pegas na mesma ordem
 * global: primeiro a conta de menor id, depois a de maior id. Assim não existe
 * espera circular (A espera B enquanto B espera A). Além disso cada tentativa
 * tem tempo limite: se não conseguir, solta o que já pegou e tenta de novo até
 * o prazo total; passado o prazo, desiste.
 *
 * <p>No JGroups 5.3 a classe {@link LockService} está marcada como
 * {@code @Deprecated}, mas continua funcionando; isso está nos pontos fracos
 * do relatório.
 */
@SuppressWarnings("deprecation")
final class TravasContas {

    /** As duas travas pegas por {@link #lockContas}. */
    static final class Par {
        final long menor;
        final long maior;
        private final Lock primeira;
        private final Lock segunda;

        private Par(long menor, long maior, Lock primeira, Lock segunda) {
            this.menor = menor;
            this.maior = maior;
            this.primeira = primeira;
            this.segunda = segunda;
        }
    }

    /** Tempo de cada tentativa de pegar uma trava. */
    private static final long TENTATIVA_MS = 1_500;

    private final LockService servico;
    private final long esperaMs;

    TravasContas(LockService servico, long esperaMs) {
        this.servico = servico;
        this.esperaMs = esperaMs;
    }

    /**
     * Trava as contas {@code a} e {@code b} (menor id primeiro). Devolve
     * {@code null} se não conseguiu as duas dentro do tempo limite; nesse caso
     * nenhuma trava fica presa.
     */
    Par lockContas(long a, long b) throws InterruptedException {
        long menor = Math.min(a, b);
        long maior = Math.max(a, b);
        long limite = System.currentTimeMillis() + esperaMs;
        // Tentativas curtas em vez de uma espera longa: se uma resposta do
        // coordenador de travas atrasar, esta réplica solta o que pegou, espera
        // um pouco e tenta de novo, sem segurar a outra conta por muito tempo.
        while (true) {
            Par par = tentaPegarAsDuas(menor, maior);
            if (par != null) {
                return par;
            }
            long resta = limite - System.currentTimeMillis();
            if (resta <= 0) {
                return null;
            }
            Thread.sleep(Math.min(resta, 20 + ThreadLocalRandom.current().nextInt(80)));
        }
    }

    private Par tentaPegarAsDuas(long menor, long maior) throws InterruptedException {
        Lock primeira = servico.getLock(nome(menor));
        if (!primeira.tryLock(TENTATIVA_MS, TimeUnit.MILLISECONDS)) {
            return null;
        }
        Lock segunda = servico.getLock(nome(maior));
        boolean pegouSegunda = false;
        try {
            pegouSegunda = segunda.tryLock(TENTATIVA_MS, TimeUnit.MILLISECONDS);
        } finally {
            if (!pegouSegunda) {
                primeira.unlock();
            }
        }
        return pegouSegunda ? new Par(menor, maior, primeira, segunda) : null;
    }

    /** Solta as duas travas, na ordem inversa da aquisição. */
    void unlockContas(Par par) {
        if (par == null) {
            return;
        }
        try {
            par.segunda.unlock();
        } finally {
            par.primeira.unlock();
        }
    }

    private static String nome(long idConta) {
        return "conta-" + idConta;
    }
}
