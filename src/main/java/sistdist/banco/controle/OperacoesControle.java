package sistdist.banco.controle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.UUID;
import org.jgroups.blocks.atomic.SyncCounter;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.Transacao;

/**
 * Regras de negócio da camada de controle. Estes métodos rodam na réplica
 * sorteada pelo coordenador (balanceamento) e falam com a camada de dados por
 * RMI.
 *
 * <p>Divisão de responsabilidades: o controle confere sessão e parâmetros,
 * gera o UID, calcula o hash da senha e trava as contas; a camada de dados
 * aplica as escritas em ordem total nas suas réplicas e faz a verificação
 * final de saldo e de nome duplicado.
 */
final class OperacoesControle {

    static final String SESSAO_INVALIDA = "Sessão inválida, faça login novamente";
    static final String DADOS_INDISPONIVEL = "Camada de dados indisponível, tente novamente em instantes";
    static final String DADOS_INICIANDO = "Sistema iniciando, aguarde as réplicas de dados";
    static final String OCUPADO = "Sistema ocupado, tente novamente";

    private static final int TAMANHO_MAXIMO_NOME = 80;

    private final ServidorControle servidor;
    private final EstadoReplicado estado;
    private final AcessoDados dados;
    private final TravasContas travas;

    /** Maior id de conta visto na camada de dados (-1 = ainda não consultado). */
    private volatile long maiorIdDados = -1;

    OperacoesControle(ServidorControle servidor, EstadoReplicado estado, AcessoDados dados, TravasContas travas) {
        this.servidor = servidor;
        this.estado = estado;
        this.dados = dados;
        this.travas = travas;
    }

    // ------------------------------------------------------------------
    // Abertura de conta e UID distribuído
    // ------------------------------------------------------------------

    Resposta<Long> abreConta(String nome, String senha) {
        String nomeLimpo = nome == null ? "" : nome.trim().replaceAll("\\s+", " ");
        if (nomeLimpo.isEmpty()) {
            return Resposta.falha("Informe o nome do cliente");
        }
        if (nomeLimpo.length() > TAMANHO_MAXIMO_NOME) {
            return Resposta.falha("Nome muito longo (máximo de " + TAMANHO_MAXIMO_NOME + " caracteres)");
        }
        if (senha == null || senha.isEmpty()) {
            return Resposta.falha("Informe uma senha");
        }
        try {
            if (!dados.chama("pronto", d -> d.pronto())) {
                return Resposta.falha(DADOS_INICIANDO);
            }
            return criaNovaConta(nomeLimpo, sha256(senha));
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
    }

    /**
     * Gera o UID da conta com o contador atômico do JGroups, propaga o novo
     * UID às réplicas de controle e pede à camada de dados que crie a conta.
     */
    Resposta<Long> criaNovaConta(String nome, String senhaHash) throws AcessoDados.Indisponivel {
        long id;
        try {
            id = proximoUid();
            servidor.replica(Atualizacao.novoUid(id));
        } catch (AcessoDados.Indisponivel e) {
            throw e;
        } catch (Exception e) {
            ServidorControle.log("falha ao gerar UID: " + e);
            return Resposta.falha("Não foi possível gerar o número da conta, tente novamente");
        }
        String idOperacao = UUID.randomUUID().toString();
        Resposta<Void> r = dados.chama("criaConta", d -> d.criaConta(id, nome, senhaHash, idOperacao));
        if (!r.ok()) {
            // O id fica sem uso (por exemplo, nome duplicado); isso não causa problema.
            ServidorControle.log("abertura recusada para \"" + nome + "\" (id " + id + "): " + r.mensagem());
            return Resposta.falha(r.mensagem());
        }
        ServidorControle.log("conta " + id + " aberta para \"" + nome + "\"");
        return Resposta.sucesso(id);
    }

    /**
     * {@code incrementAndGet} no contador "contas" (protocolo COUNTER). Se o
     * contador estiver atrás do maior UID conhecido (por exemplo, depois de
     * todas as réplicas de controle terem parado, já que o COUNTER fica só em
     * memória), ele é avançado antes.
     */
    private long proximoUid() throws Exception {
        if (maiorIdDados < 0) {
            maiorIdDados = dados.chama("maiorIdConta", d -> d.maiorIdConta());
        }
        long minimo = Math.max(maiorIdDados, estado.ultimoUid());
        SyncCounter contador = servidor.contador();
        long id = contador.incrementAndGet();
        while (id <= minimo) {
            contador.compareAndSet(id, minimo);
            id = contador.incrementAndGet();
        }
        return id;
    }

    // ------------------------------------------------------------------
    // Sessões
    // ------------------------------------------------------------------

    Resposta<String> autentica(long idConta, String senha) {
        if (senha == null) {
            return Resposta.falha("Conta ou senha incorretas");
        }
        try {
            if (!dados.chama("pronto", d -> d.pronto())) {
                return Resposta.falha(DADOS_INICIANDO);
            }
            String hash = sha256(senha);
            if (!dados.chama("confereCredenciais", d -> d.confereCredenciais(idConta, hash))) {
                return Resposta.falha("Conta ou senha incorretas");
            }
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
        String token = UUID.randomUUID().toString();
        try {
            servidor.replica(Atualizacao.abreSessao(token, idConta));
        } catch (Exception e) {
            ServidorControle.log("falha ao replicar a sessão: " + e);
            return Resposta.falha("Não foi possível registrar a sessão, tente novamente");
        }
        ServidorControle.log("login da conta " + idConta);
        return Resposta.sucesso(token);
    }

    Resposta<Void> encerraSessao(String token) {
        Long conta = estado.contaDaSessao(token);
        if (conta == null) {
            // Logout repetido (por exemplo, depois de uma falha no gateway): não é erro.
            return Resposta.sucesso(null);
        }
        try {
            servidor.replica(Atualizacao.encerraSessao(token));
        } catch (Exception e) {
            ServidorControle.log("falha ao replicar o logout: " + e);
            return Resposta.falha("Não foi possível encerrar a sessão, tente novamente");
        }
        ServidorControle.log("logout da conta " + conta);
        return Resposta.sucesso(null);
    }

    // ------------------------------------------------------------------
    // Consultas: conferem o token e repassam à camada de dados
    // ------------------------------------------------------------------

    Resposta<Long> consultaSaldo(String token) {
        Long conta = estado.contaDaSessao(token);
        if (conta == null) {
            return Resposta.falha(SESSAO_INVALIDA);
        }
        try {
            return dados.chama("consultaSaldo", d -> d.consultaSaldo(conta));
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
    }

    Resposta<ArrayList<Transacao>> consultaExtrato(String token) {
        Long conta = estado.contaDaSessao(token);
        if (conta == null) {
            return Resposta.falha(SESSAO_INVALIDA);
        }
        try {
            return dados.chama("consultaExtrato", d -> d.consultaExtrato(conta));
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
    }

    Resposta<ArrayList<ContaResumo>> pesquisaPorNome(String token, String trecho) {
        if (estado.contaDaSessao(token) == null) {
            return Resposta.falha(SESSAO_INVALIDA);
        }
        String busca = trecho == null ? "" : trecho.trim();
        try {
            return Resposta.sucesso(dados.chama("pesquisaPorNome", d -> d.pesquisaPorNome(busca)));
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
    }

    Resposta<Auditoria> consultaAuditoria() {
        try {
            return Resposta.sucesso(dados.chama("auditoria", d -> d.auditoria()));
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        }
    }

    // ------------------------------------------------------------------
    // Transferência
    // ------------------------------------------------------------------

    Resposta<Void> realizaTransferencia(String token, long idDestino, long valorCentavos, String idOperacao) {
        Long origem = estado.contaDaSessao(token);
        if (origem == null) {
            return Resposta.falha(SESSAO_INVALIDA);
        }
        if (idOperacao == null || idOperacao.isBlank()) {
            return Resposta.falha("Pedido sem identificador de operação");
        }
        if (valorCentavos <= 0) {
            return Resposta.falha("O valor da transferência deve ser maior que zero");
        }
        if (idDestino == origem) {
            return Resposta.falha("Não é possível transferir para a própria conta");
        }
        TravasContas.Par par = null;
        try {
            Resposta<Long> destino = dados.chama("consultaSaldo", d -> d.consultaSaldo(idDestino));
            if (!destino.ok()) {
                return Resposta.falha("Conta de destino não encontrada");
            }
            // O saldo da origem não é conferido aqui: a camada de dados faz essa
            // verificação dentro da ordem total, e conferir antes quebraria a
            // repetição idempotente de um pedido que já foi aplicado.
            par = lockContas(origem, idDestino);
            if (par == null) {
                ServidorControle.log("transferência " + origem + " -> " + idDestino + ": travas ocupadas");
                return Resposta.falha(OCUPADO);
            }
            Resposta<Void> r = dados.chama("transfere",
                    d -> d.transfere(origem, idDestino, valorCentavos, idOperacao));
            ServidorControle.log("transferência " + origem + " -> " + idDestino + " de " + valorCentavos
                    + " centavos: " + (r.ok() ? "ok" : r.mensagem()));
            return r;
        } catch (AcessoDados.Indisponivel e) {
            return Resposta.falha(DADOS_INDISPONIVEL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resposta.falha(OCUPADO);
        } finally {
            unlockContas(par);
        }
    }

    /** Trava distribuída das duas contas, sempre na ordem crescente de id. */
    TravasContas.Par lockContas(long contaA, long contaB) throws InterruptedException {
        return travas.lockContas(contaA, contaB);
    }

    /** Libera as travas na ordem inversa. */
    void unlockContas(TravasContas.Par par) {
        travas.unlockContas(par);
    }

    // ------------------------------------------------------------------

    static String sha256(String senha) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(senha.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
