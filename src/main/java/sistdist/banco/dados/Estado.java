package sistdist.banco.dados;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.TreeMap;
import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.Transacao;

final class Estado implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    static final int LIMITE_LOG = 1000;

    private final TreeMap<Long, Conta> contas = new TreeMap<>();
    private final HashMap<String, Long> idPorNome = new HashMap<>();
    private final HashMap<String, Resposta<Void>> aplicadas = new HashMap<>();
    private final ArrayList<Operacao> log = new ArrayList<>();
    private final ArrayList<Long> resumos = new ArrayList<>();
    private long versao;
    private long resumo;

    long versao () {
        return versao;
    }

    long resumo () {
        return resumo;
    }

    // escritas ---------------------------------------------------------
    Resposta<Void> aplica (Operacao op) {
        Resposta<Void> anterior = aplicadas.get(op.idOperacao());
        if (anterior != null) return anterior;

        Resposta<Void> resultado = (op instanceof Operacao.Abertura a)
                ? criaConta(a)
                : transfereValor((Operacao.Transferencia) op);
        aplicadas.put(op.idOperacao(), resultado);
        versao++;
        resumo = 31 * (31 * resumo + op.idOperacao().hashCode()) + Long.hashCode(op.instante());
        log.add(op);
        resumos.add(resumo);
        if (log.size() > LIMITE_LOG) {
            log.remove(0);
            resumos.remove(0);
        }
        return resultado;
    }

    private Resposta<Void> criaConta (Operacao.Abertura a) {
        String nome = a.nome() == null ? "" : a.nome().trim().replaceAll("\\s+", " ");
        String chave = nome.toLowerCase(Locale.ROOT);
        if (chave.isEmpty()) return Resposta.falha("Nome inválido.");
        if (a.senhaHash() == null) return Resposta.falha("Senha inválida.");
        if (contas.containsKey(a.idConta())) return Resposta.falha("Já existe uma conta com este identificador.");
        if (idPorNome.containsKey(chave)) return Resposta.falha("Há existe uma conta com este nome.");

        Conta conta = new Conta(a.idConta(), nome, a.senhaHash());
        contas.put(conta.id, conta);
        idPorNome.put(chave, conta.id);
        creditaSaldo(conta, Configuracao.SALDO_INICIAL_CENTAVOS);
        insereTransacaoNoExtrato(conta, a.idOperacao(), a.instante(), Transacao.Tipo.ABERTURA, 0, Configuracao.SALDO_INICIAL_CENTAVOS);
        return Resposta.sucesso(null);
    }

    private Resposta<Void> transfereValor (Operacao.Transferencia t) {
        Conta origem = contas.get(t.origem());
        Conta destino = contas.get(t.destino());
        if (t.valorCentavos() <= 0) return Resposta.falha("O valor deve ser maior que zero.");
        if (t.origem() == t.destino()) return Resposta.falha("Origem e destino são a mesma conta.");
        if (origem == null || destino == null) return Resposta.falha("Conta inexistente.");
        if (origem.saldoCentavos < t.valorCentavos()) return Resposta.falha("Saldo insuficiente.");

        debitaSaldo(origem, t.valorCentavos());
        creditaSaldo(destino, t.valorCentavos());
        insereTransacaoNoExtrato(origem, t.idOperacao(), t.instante(), Transacao.Tipo.ENVIO, destino.id, t.valorCentavos());
        insereTransacaoNoExtrato(destino, t.idOperacao(), t.instante(), Transacao.Tipo.RECEBIMENTO, origem.id, t.valorCentavos());
        return Resposta.sucesso(null);
    }

    private static void debitaSaldo (Conta conta, long valor) {
        conta.saldoCentavos -= valor;
    }

    private static void creditaSaldo (Conta conta, long valor) {
        conta.saldoCentavos += valor;
    }

    private static void insereTransacaoNoExtrato (Conta conta, String idOperacao, long instante, Transacao.Tipo tipo, long contraparte, long valor) {
        conta.extrato.add(
                new Transacao(idOperacao, instante, tipo, contraparte, valor, conta.saldoCentavos)
        );
    }

    // leituras ---------------------------------------------------------
    Resposta<Long> consultaSaldo (long idConta) {
        Conta conta = contas.get(idConta);
        return conta == null ? Resposta.falha("Conta inexistente") : Resposta.sucesso(conta.saldoCentavos);
    }

    Resposta<ArrayList<Transacao>> consultaExtrato (long idConta) {
        Conta conta = contas.get(idConta);
        return conta == null ? Resposta.falha("Conta inexistente") : Resposta.sucesso(new ArrayList<>(conta.extrato));
    }

    ArrayList<ContaResumo> pesquisaPorNome (String trecho) {
        String procurado = trecho == null ? "" : trecho.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        ArrayList<ContaResumo> encontradas = new ArrayList<>();
        for (Conta conta : contas.values()) {
            if (conta.nome.toLowerCase(Locale.ROOT).contains(procurado)) {
                encontradas.add(new ContaResumo(conta.id, conta.nome));
            }
        }
        return encontradas;
    }

    boolean confereCredenciais (long idConta, String senhaHash) {
        Conta conta = contas.get(idConta);
        return conta != null && conta.senhaHash.equals(senhaHash);
    }

    long maiorIdConta () {
        return contas.isEmpty() ? 0 : contas.lastKey();
    }

    Auditoria auditoria () {
        long montante = 0;
        for (Conta conta : contas.values()) {
            montante += conta.saldoCentavos;
        }
        return new Auditoria(montante, contas.size());
    }

    ArrayList<Operacao> operacoesDepoisDe (long v, long resumoDeQuemPede) {
        long primeira = versao - log.size();
        boolean mesmaHistoria = v == 0 ? primeira == 0 : v > primeira && v <= versao && resumos.get((int) (v - primeira - 1)) == resumoDeQuemPede;
        return mesmaHistoria ? new ArrayList<>(log.subList((int) (v - primeira), log.size())) : null;
    }
}
