package sistdist.banco.dados;

import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoDados;
import sistdist.banco.comum.Transacao;


public final class TesteDados {
    private static final long SALDO = Configuracao.SALDO_INICIAL_CENTAVOS;
    private static final int CONTAS = 4;
    private static volatile ServicoDados dados;
    private static int falhas;
    private static final AtomicInteger abandonadas = new AtomicInteger();

    private interface Chamada<T> {
        T executa () throws Exception;
    }

    public static void main(String[] args) throws Exception {
        int segundos = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        dados = (ServicoDados) Configuracao.buscar(Configuracao.DADOS);
        while (!chama(() -> dados.pronto())) {
            System.out.println("Agurdando a camada de dados ficar pronta...");
            Thread.sleep(1000);
        }

        String rodada = Long.toString(System.currentTimeMillis() % 1_000_000);
        Auditoria inicio = chama(() -> dados.auditoria());
        long base = chama(() -> dados.maiorIdConta());

        // Abertura de contas e regras de nome
        long[] ids = new long[CONTAS];
        for (int i = 0; i < CONTAS; i++) {
            ids[i] = base + 1 + i;
            confere(criaConta(ids[i], "Cliente " + rodada + " " + i, novoId()).ok(), "Abre a conta " + ids[i]);
        }

        confere(!criaConta(base + CONTAS + 1, " cliente " + rodada + "   0 ", novoId()).ok(), "Recusa nome repetido (maiúsculas e espaços diferentes)");
        confere(!criaConta(ids[0], "Outro " + rodada, novoId()).ok(), "Recusa id de conta repetido");

        String idAbertura = novoId();
        Resposta<Void> primeira = criaConta(base + CONTAS + 2, "Repetido " + rodada, idAbertura);
        Resposta<Void> repetida = criaConta(base + CONTAS + 2, "Repetido " + rodada, idAbertura);
        confere(primeira.ok() && primeira.equals(repetida), "Repetir o idOperacao da abertura devolve o mesmo resultado");

        // Recusas de transferência
        confere(!transfere(ids[0], ids[1], SALDO + 1, novoId()).ok(), "Recusa saldo insuficiente");
        confere(!transfere(ids[0], ids[0], 100, novoId()).ok(), "Recusa transferência para mesma conta");
        confere(!transfere(ids[0], 999_999_999L, 100, novoId()).ok(), "Recusa conta inexistente");
        confere(!transfere(ids[0], ids[1], 0, novoId()).ok(), "Recusa valor zero");
        confere(!transfere(ids[0], ids[1], -500, novoId()).ok(), "Recusa valor negativo");

        // Repetição de transferência
        String idTransferencia = novoId();
        Resposta<Void> t1 = transfere(ids[0], ids[1], 500, idTransferencia);
        Resposta<Void> t2 = transfere(ids[0], ids[1], 500, idTransferencia);
        confere(t1.ok() && t1.equals(t2), "Repetir o idOperacao da transferencia devolve o mesmo resultado");
        confere(saldo(ids[0]) == SALDO - 500 && saldo(ids[1]) == SALDO + 500, "A repetição não debitou duas vezes");

        // TransferÊncia concorrentes cruzadas
        int feitas = carga(ids, 8, 25, System.currentTimeMillis() + segundos * 1000L);
        System.out.println("Transferências concorrentes aceitas: " + feitas);

        // Conferências finais
        long soma = 0;
        int envios = 0;
        for (long id : ids) {
            long saldo = saldo(id);
            soma += saldo;
            ArrayList<Transacao> extrato = chama(() -> dados.consultaExtrato(id)).valor();
            confere(
                extrato.get(0).tipo() == Transacao.Tipo.ABERTURA &&
                extrato.get(extrato.size() - 1).saldoAposCentavos() == saldo &&
                saldo >= 0,
                "Extrato e saldo da conta" + id + "batem (saldo " + saldo + ")"
            );
            envios += (int) extrato.stream().filter(t -> t.tipo() == Transacao.Tipo.ENVIO).count();
        }

        confere(soma == CONTAS * SALDO, "A soma dos saldos das contas do teste não mudou");
        int esperados = feitas + 1;
        confere(envios >= esperados && envios <= esperados + abandonadas.get(), "Cada transferência aceita aparece uma única vez nos extratos (" + envios + ")");

        ArrayList<ContaResumo> achadas = chama(() -> dados.pesquisaPorNome("CLIENTE " + rodada));
        confere(achadas.size() == CONTAS, "A pesquisa por nome acha as " + CONTAS + " contas");
        confere(chama(() -> dados.confereCredenciais(ids[0], "hash")), "Credenciais certas são aceitas");
        confere(!chama(() -> dados.confereCredenciais(ids[0], "errada")), "Credenciais erradas são recusadas");

        Auditoria fim = chama(() -> dados.auditoria());
        confere(fim.consistente() && fim.quantidadeContas() == inicio.quantidadeContas() + CONTAS + 1, "Auditoria consistente: " + fim);

        System.out.println(falhas == 0 ? "TODOS OS TESTES PASSARAM" : falhas + " TESTE(S) FALHARAM");
        System.exit(falhas == 0 ? 0 : 1);
    }

    /** Threads com transferências aleatórias entre as contas: no mínimo porThread cada, até o prazo. */
    private static int carga(long[] ids, int threads, int porThread, long prazo) throws InterruptedException {
        AtomicInteger aceitas = new AtomicInteger();
        Thread[] grupo = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            grupo[t] = new Thread(() -> {
                ThreadLocalRandom aleatorio = ThreadLocalRandom.current();
                for (int i = 0; i < porThread || System.currentTimeMillis() < prazo; i++) {
                    int a = aleatorio.nextInt(ids.length);
                    int b = (a + 1 + aleatorio.nextInt(ids.length - 1)) % ids.length;
                    try {
                        if (transfere(ids[a], ids[b], 1 + aleatorio.nextInt(50_000), novoId()).ok()) {
                            aceitas.incrementAndGet();
                        }
                    } catch (Exception e) {
                        abandonadas.incrementAndGet(); // pode ter sido aplicada ou não
                        System.out.println("transferência abandonada: " + e);
                    }
                }
            });
            grupo[t].start();
        }
        for (Thread thread : grupo) {
            thread.join();
        }
        return aceitas.get();
    }

    private static Resposta<Void> criaConta(long id, String nome, String idOperacao) throws Exception {
        return chama(() -> dados.criaConta(id, nome, "hash", idOperacao));
    }

    private static Resposta<Void> transfere(long origem, long destino, long valor, String idOperacao)
            throws Exception {
        return chama(() -> dados.transfere(origem, destino, valor, idOperacao));
    }

    private static long saldo(long id) throws Exception {
        return chama(() -> dados.consultaSaldo(id)).valor();
    }

    /** Em falha de comunicação, procura Dados de novo e repete o mesmo pedido (mesmo idOperacao). */
    private static <T> T chama(Chamada<T> chamada) throws Exception {
        for (int tentativa = 1; ; tentativa++) {
            try {
                return chamada.executa();
            } catch (RemoteException e) {
                if (tentativa == 15) {
                    throw e;
                }
                System.out.println("falha de comunicação (" + e.getMessage() + "), tentando de novo");
                Thread.sleep(1000);
                try {
                    dados = (ServicoDados) Configuracao.buscar(Configuracao.DADOS);
                } catch (Exception ignorada) {
                    // servidor de nomes ou novo coordenador ainda indisponível: tenta na próxima volta
                }
            }
        }
    }

    private static void confere(boolean condicao, String descricao) {
        System.out.println((condicao ? "OK " : "FALHOU ") + descricao);
        if (!condicao) {
            falhas++;
        }
    }

    private static String novoId() {
        return UUID.randomUUID().toString();
    }
}
