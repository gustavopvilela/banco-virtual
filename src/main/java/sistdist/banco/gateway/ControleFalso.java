package sistdist.banco.gateway;

import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoControle;
import sistdist.banco.comum.Transacao;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

public class ControleFalso implements ServicoControle {

    private static class Conta {
        final long id;
        final String nome;
        final String nomeNormalizado;
        final String senha;
        long saldoCentavos;
        final ArrayList<Transacao> extrato;

        Conta(long id, String nome, String nomeNormalizado, String senha) {
            this.id = id;
            this.nome = nome;
            this.nomeNormalizado = nomeNormalizado;
            this.senha = senha;
            this.saldoCentavos = Configuracao.SALDO_INICIAL_CENTAVOS;
            this.extrato = new ArrayList<>();
            this.extrato.add(new Transacao(
                    UUID.randomUUID().toString(),
                    System.currentTimeMillis(),
                    Transacao.Tipo.ABERTURA,
                    0L,
                    Configuracao.SALDO_INICIAL_CENTAVOS,
                    this.saldoCentavos
            ));
        }
    }

    private long proximoId = 1L;
    private final Map<Long, Conta> contas = new HashMap<>();
    private final Map<String, Long> sessoes = new HashMap<>();
    private final Map<String, Resposta<Void>> operacoesAplicadas = new HashMap<>();

    public static void main(String[] args) throws Exception {
        ControleFalso controle = new ControleFalso();
        ServicoControle stub = (ServicoControle) UnicastRemoteObject.exportObject(controle, 0);
        Configuracao.registrar(Configuracao.CONTROLE, stub);

        System.out.println("[ControleFalso] Registrado no servidor de nomes como '"
                + Configuracao.CONTROLE + "' (host=" + Configuracao.hostNomes() + ").");

        CountDownLatch manterVivo = new CountDownLatch(1);
        manterVivo.await();
    }

    private static String normalizarNome(String nome) {
        return nome.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private Conta validarSessao(String token) {
        if (token == null) {
            return null;
        }
        Long idConta = sessoes.get(token);
        if (idConta == null) {
            return null;
        }
        return contas.get(idConta);
    }

    @Override
    public synchronized Resposta<Long> abreConta(String nome, String senha) throws RemoteException {
        if (nome == null || nome.trim().isEmpty()) {
            return Resposta.falha("Nome inválido.");
        }
        if (senha == null || senha.isEmpty()) {
            return Resposta.falha("Senha inválida.");
        }

        String nomeLimpo = nome.trim().replaceAll("\\s+", " ");
        String normalizado = normalizarNome(nomeLimpo);

        for (Conta existente : contas.values()) {
            if (existente.nomeNormalizado.equals(normalizado)) {
                return Resposta.falha("Já existe uma conta cadastrada com esse nome.");
            }
        }

        long id = proximoId;
        proximoId++;
        Conta nova = new Conta(id, nomeLimpo, normalizado, senha);
        contas.put(id, nova);

        System.out.println("[ControleFalso] Conta aberta: #" + id + " (" + nomeLimpo + ")");
        return Resposta.sucesso(id);
    }

    @Override
    public synchronized Resposta<String> autentica(long idConta, String senha) throws RemoteException {
        Conta conta = contas.get(idConta);
        if (conta == null || !conta.senha.equals(senha)) {
            return Resposta.falha("ID da conta ou senha incorretos.");
        }

        String token = UUID.randomUUID().toString();
        sessoes.put(token, idConta);
        System.out.println("[ControleFalso] Login aceito para conta #" + idConta);
        return Resposta.sucesso(token);
    }

    @Override
    public synchronized Resposta<Void> encerraSessao(String token) throws RemoteException {
        if (token != null) {
            sessoes.remove(token);
        }
        return Resposta.sucesso(null);
    }

    @Override
    public synchronized Resposta<Long> consultaSaldo(String token) throws RemoteException {
        Conta conta = validarSessao(token);
        if (conta == null) {
            return Resposta.falha("Sessão inválida, faça login novamente.");
        }
        return Resposta.sucesso(conta.saldoCentavos);
    }

    @Override
    public synchronized Resposta<ArrayList<Transacao>> consultaExtrato(String token)
            throws RemoteException {
        Conta conta = validarSessao(token);
        if (conta == null) {
            return Resposta.falha("Sessão inválida, faça login novamente.");
        }
        return Resposta.sucesso(new ArrayList<>(conta.extrato));
    }

    @Override
    public synchronized Resposta<ArrayList<ContaResumo>> pesquisaPorNome(String token, String trecho)
            throws RemoteException {
        Conta contaLogada = validarSessao(token);
        if (contaLogada == null) {
            return Resposta.falha("Sessão inválida, faça login novamente.");
        }

        String filtro = (trecho == null) ? "" : normalizarNome(trecho);
        ArrayList<ContaResumo> resultado = new ArrayList<>();

        for (Conta c : contas.values()) {
            if (filtro.isEmpty() || c.nomeNormalizado.contains(filtro)) {
                resultado.add(new ContaResumo(c.id, c.nome));
            }
        }
        return Resposta.sucesso(resultado);
    }

    @Override
    public synchronized Resposta<Void> realizaTransferencia(String token, long idDestino,
                                                            long valorCentavos, String idOperacao)
            throws RemoteException {
        Conta origem = validarSessao(token);
        if (origem == null) {
            return Resposta.falha("Sessão inválida, faça login novamente.");
        }

        if (idOperacao != null && operacoesAplicadas.containsKey(idOperacao)) {
            return operacoesAplicadas.get(idOperacao);
        }

        if (valorCentavos <= 0) {
            return Resposta.falha("O valor da transferência deve ser maior que zero.");
        }
        if (origem.id == idDestino) {
            return Resposta.falha("Não é permitido transferir para a própria conta.");
        }

        Conta destino = contas.get(idDestino);
        if (destino == null) {
            return Resposta.falha("Conta de destino não encontrada.");
        }
        if (origem.saldoCentavos < valorCentavos) {
            return Resposta.falha("Saldo insuficiente.");
        }

        long instante = System.currentTimeMillis();
        origem.saldoCentavos -= valorCentavos;
        destino.saldoCentavos += valorCentavos;

        origem.extrato.add(new Transacao(
                idOperacao, instante, Transacao.Tipo.ENVIO, destino.id,
                valorCentavos, origem.saldoCentavos
        ));
        destino.extrato.add(new Transacao(
                idOperacao, instante, Transacao.Tipo.RECEBIMENTO, origem.id,
                valorCentavos, destino.saldoCentavos
        ));

        Resposta<Void> resposta = Resposta.sucesso(null);
        if (idOperacao != null) {
            operacoesAplicadas.put(idOperacao, resposta);
        }

        System.out.println("[ControleFalso] Transferência: #" + origem.id + " -> #"
                + destino.id + " (" + valorCentavos + " centavos)");
        return resposta;
    }

    @Override
    public synchronized Resposta<Auditoria> consultaAuditoria() throws RemoteException {
        long montante = 0L;
        for (Conta c : contas.values()) {
            montante += c.saldoCentavos;
        }
        return Resposta.sucesso(new Auditoria(montante, contas.size()));
    }
}