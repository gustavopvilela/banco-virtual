package sistdist.banco.cliente;

import sistdist.banco.comum.Auditoria;
import sistdist.banco.comum.Configuracao;
import sistdist.banco.comum.ContaResumo;
import sistdist.banco.comum.Resposta;
import sistdist.banco.comum.ServicoBanco;
import sistdist.banco.comum.Transacao;

import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Scanner;
import java.util.UUID;

public class Cliente {

    private static final int MAX_TENTATIVAS_RECONEXAO = 6;
    private static final long ESPERA_RECONEXAO_MS = 1000L;
    private static final DateTimeFormatter FORMATO_DATA =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private final Scanner entrada;
    private ServicoBanco banco;
    private String token;
    private long idContaLogada;

    public Cliente() {
        this.entrada = new Scanner(System.in);
        this.banco = null;
        this.token = null;
        this.idContaLogada = -1L;
    }

    public static void iniciar() throws Exception {
        Cliente cliente = new Cliente();
        cliente.executar();
    }

    private void executar() {
        System.out.println("==============================================");
        System.out.println("          BANCO VIRTUAL DISTRIBUIDO           ");
        System.out.println("==============================================");

        boolean executando = true;
        while (executando) {
            exibirRodapeAuditoria();

            if (token == null) {
                executando = menuDeslogado();
            } else {
                menuLogado();
            }
        }

        System.out.println("Encerrando cliente. Até logo!");
    }

    private boolean menuDeslogado() {
        System.out.println("\n--- MENU INICIAL ---");
        System.out.println("1 - Abrir conta");
        System.out.println("2 - Entrar (login)");
        System.out.println("0 - Sair");
        System.out.print("Opção: ");

        String opcao = lerLinha().trim();
        if (opcao.equals("1")) {
            fluxoAbrirConta();
        } else if (opcao.equals("2")) {
            fluxoLogin();
        } else if (opcao.equals("0")) {
            return false;
        } else {
            System.out.println("Opção inválida.");
        }
        return true;
    }

    private void menuLogado() {
        System.out.println("\n--- CONTA #" + idContaLogada + " ---");
        System.out.println("1 - Consultar saldo");
        System.out.println("2 - Consultar extrato");
        System.out.println("3 - Pesquisar cliente por nome");
        System.out.println("4 - Transferir valor");
        System.out.println("5 - Sair da conta (logout)");
        System.out.print("Opção: ");

        String opcao = lerLinha().trim();
        if (opcao.equals("1")) {
            fluxoSaldo();
        } else if (opcao.equals("2")) {
            fluxoExtrato();
        } else if (opcao.equals("3")) {
            fluxoPesquisarCliente();
        } else if (opcao.equals("4")) {
            fluxoTransferir();
        } else if (opcao.equals("5")) {
            fluxoLogout();
        } else {
            System.out.println("Opção inválida.");
        }
    }

    /** Lê uma linha; no fim da entrada (Ctrl+D / Ctrl+Z) encerra a sessão e sai sem exceção. */
    private String lerLinha() {
        if (!entrada.hasNextLine()) {
            System.out.println();
            if (token != null) {
                String tokenAtual = token;
                chamarBanco(b -> b.requisitaLogout(tokenAtual));
            }
            System.out.println("Entrada encerrada. Até logo!");
            System.exit(0);
        }
        return entrada.nextLine();
    }

    private void fluxoAbrirConta() {
        System.out.print("Nome completo: ");
        String nome = lerLinha().trim();
        if (nome.isEmpty()) {
            System.out.println("Erro: o nome não pode ficar vazio.");
            return;
        }

        System.out.print("Senha: ");
        String senha = lerLinha();
        if (senha.isEmpty()) {
            System.out.println("Erro: a senha não pode ficar vazia.");
            return;
        }

        Resposta<Long> resposta = chamarBanco(b -> b.requisitaAberturaDeConta(nome, senha));
        if (resposta.ok()) {
            System.out.println("Conta aberta com sucesso! Seu ID de conta é: " + resposta.valor());
            System.out.println("Saldo inicial: " + formatarReais(Configuracao.SALDO_INICIAL_CENTAVOS));
        } else {
            System.out.println("Erro: " + resposta.mensagem());
        }
    }

    private void fluxoLogin() {
        System.out.print("ID da conta: ");
        String idTexto = lerLinha().trim();
        long idConta;
        try {
            idConta = Long.parseLong(idTexto);
        } catch (NumberFormatException e) {
            System.out.println("Erro: informe um ID numérico válido.");
            return;
        }

        System.out.print("Senha: ");
        String senha = lerLinha();

        Resposta<String> resposta = chamarBanco(b -> b.requisitaLogin(idConta, senha));
        if (resposta.ok()) {
            this.token = resposta.valor();
            this.idContaLogada = idConta;
            System.out.println("Login realizado com sucesso na conta #" + idContaLogada + ".");
        } else {
            System.out.println("Erro: " + resposta.mensagem());
        }
    }

    private void fluxoLogout() {
        String tokenAtual = this.token;
        Resposta<Void> resposta = chamarBanco(b -> b.requisitaLogout(tokenAtual));
        this.token = null;
        this.idContaLogada = -1L;

        if (resposta.ok()) {
            System.out.println("Sessão encerrada com sucesso.");
        } else {
            System.out.println("Sessão encerrada localmente (" + resposta.mensagem() + ").");
        }
    }

    private void fluxoSaldo() {
        String tokenAtual = this.token;
        Resposta<Long> resposta = chamarBanco(b -> b.requisitaSaldo(tokenAtual));
        if (resposta.ok()) {
            System.out.println("Saldo atual: " + formatarReais(resposta.valor()));
        } else {
            tratarErroSessaoOuMensagem(resposta.mensagem());
        }
    }

    private void fluxoExtrato() {
        String tokenAtual = this.token;
        Resposta<ArrayList<Transacao>> resposta = chamarBanco(b -> b.requisitaExtrato(tokenAtual));
        if (!resposta.ok()) {
            tratarErroSessaoOuMensagem(resposta.mensagem());
            return;
        }

        ArrayList<Transacao> transacoes = resposta.valor();
        if (transacoes == null || transacoes.isEmpty()) {
            System.out.println("Nenhuma movimentação registrada.");
            return;
        }

        System.out.println("\n--- EXTRATO DA CONTA #" + idContaLogada + " ---");
        for (int i = 0; i < transacoes.size(); i++) {
            Transacao t = transacoes.get(i);
            String data = formatarInstante(t.instante());
            String contraparte;
            if (t.tipo() == Transacao.Tipo.ABERTURA || t.contraparte() <= 0) {
                contraparte = "-";
            } else {
                contraparte = "Conta #" + t.contraparte();
            }

            System.out.println(data
                    + " | " + t.tipo()
                    + " | Contraparte: " + contraparte
                    + " | Valor: " + formatarReais(t.valorCentavos())
                    + " | Saldo após: " + formatarReais(t.saldoAposCentavos()));
        }
    }

    private void fluxoPesquisarCliente() {
        System.out.print("Parte do nome (ou Enter para listar todos): ");
        String trecho = lerLinha().trim();

        String tokenAtual = this.token;
        Resposta<ArrayList<ContaResumo>> resposta =
                chamarBanco(b -> b.requisitaPesquisaPorNome(tokenAtual, trecho));
        if (!resposta.ok()) {
            tratarErroSessaoOuMensagem(resposta.mensagem());
            return;
        }

        ArrayList<ContaResumo> encontrados = resposta.valor();
        if (encontrados == null || encontrados.isEmpty()) {
            System.out.println("Nenhum cliente encontrado.");
            return;
        }

        System.out.println("\nClientes encontrados:");
        for (int i = 0; i < encontrados.size(); i++) {
            ContaResumo c = encontrados.get(i);
            System.out.println("  Conta #" + c.id() + " - " + c.nome());
        }
    }

    private void fluxoTransferir() {
        System.out.print("Digite parte do nome do destinatário: ");
        String trecho = lerLinha().trim();

        String tokenAtual = this.token;
        Resposta<ArrayList<ContaResumo>> busca =
                chamarBanco(b -> b.requisitaPesquisaPorNome(tokenAtual, trecho));
        if (!busca.ok()) {
            tratarErroSessaoOuMensagem(busca.mensagem());
            return;
        }

        ArrayList<ContaResumo> candidatos = busca.valor();
        if (candidatos == null || candidatos.isEmpty()) {
            System.out.println("Nenhum destinatário encontrado com esse nome.");
            return;
        }

        System.out.println("\nEscolha o destinatário:");
        for (int i = 0; i < candidatos.size(); i++) {
            ContaResumo c = candidatos.get(i);
            System.out.println((i + 1) + " - " + c.nome() + " (Conta #" + c.id() + ")");
        }
        System.out.println("0 - Cancelar");
        System.out.print("Número: ");

        int escolha;
        try {
            escolha = Integer.parseInt(lerLinha().trim());
        } catch (NumberFormatException e) {
            System.out.println("Erro: escolha inválida.");
            return;
        }

        if (escolha == 0) {
            System.out.println("Transferência cancelada.");
            return;
        }
        if (escolha < 1 || escolha > candidatos.size()) {
            System.out.println("Erro: destinatário fora da lista.");
            return;
        }

        ContaResumo destino = candidatos.get(escolha - 1);

        System.out.print("Valor a transferir (ex.: 150,50): R$ ");
        String valorTexto = lerLinha().trim();
        long valorCentavos = parseValorCentavos(valorTexto);
        if (valorCentavos <= 0) {
            System.out.println("Erro: informe um valor positivo válido (ex.: 100 ou 150,50).");
            return;
        }

        // Gera o idOperacao uma única vez para reaproveitar em caso de reconexão (A4)
        String idOperacao = UUID.randomUUID().toString();
        long idDestino = destino.id();

        Resposta<Void> resposta = chamarBanco(
                b -> b.requisitaTransferencia(tokenAtual, idDestino, valorCentavos, idOperacao));

        if (resposta.ok()) {
            System.out.println("Transferência de " + formatarReais(valorCentavos)
                    + " para " + destino.nome() + " (Conta #" + idDestino + ") realizada com sucesso!");
            fluxoSaldo();
        } else {
            tratarErroSessaoOuMensagem(resposta.mensagem());
        }
    }

    private void exibirRodapeAuditoria() {
        Resposta<Auditoria> resposta = chamarBanco(ServicoBanco::requisitaAuditoria);
        System.out.println("\n--------------------------------------------------------------------");
        if (resposta.ok() && resposta.valor() != null) {
            Auditoria a = resposta.valor();
            long esperado = a.quantidadeContas() * Configuracao.SALDO_INICIAL_CENTAVOS;
            String status = a.consistente() ? "OK" : "DIVERGENTE";
            System.out.println("Montante: " + formatarReais(a.montanteCentavos())
                    + " | contas: " + a.quantidadeContas()
                    + " | esperado: " + formatarReais(esperado)
                    + " | " + status);
        } else {
            String motivo = (resposta.mensagem() != null) ? resposta.mensagem() : "indisponível";
            System.out.println("Auditoria indisponível: " + motivo);
        }
        System.out.println("--------------------------------------------------------------------");
    }

    private void tratarErroSessaoOuMensagem(String mensagem) {
        System.out.println("Erro: " + mensagem);
        if (mensagem != null && mensagem.toLowerCase().contains("sessão inválida")) {
            this.token = null;
            this.idContaLogada = -1L;
        }
    }

    @FunctionalInterface
    private interface ChamadaBanco<T> {
        Resposta<T> executar(ServicoBanco servico) throws RemoteException;
    }

    private <T> Resposta<T> chamarBanco(ChamadaBanco<T> chamada) {
        for (int tentativa = 1; tentativa <= MAX_TENTATIVAS_RECONEXAO; tentativa++) {
            try {
                if (banco == null) {
                    banco = (ServicoBanco) Configuracao.buscar(Configuracao.BANCO);
                }
                return chamada.executar(banco);
            } catch (RemoteException | NotBoundException e) {
                banco = null;
                if (tentativa == 1) {
                    System.out.println("[Conexão com o gateway perdida. Reconectando...]");
                }
                if (tentativa < MAX_TENTATIVAS_RECONEXAO) {
                    try {
                        Thread.sleep(ESPERA_RECONEXAO_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        return Resposta.falha("Não foi possível reconectar ao gateway do banco. Tente novamente.");
    }

    public static String formatarReais(long centavos) {
        boolean negativo = centavos < 0;
        long absoluto = Math.abs(centavos);
        long reais = absoluto / 100L;
        long resto = absoluto % 100L;

        String reaisStr = Long.toString(reais);
        StringBuilder comPontos = new StringBuilder();
        int contador = 0;
        for (int i = reaisStr.length() - 1; i >= 0; i--) {
            if (contador > 0 && contador % 3 == 0) {
                comPontos.append('.');
            }
            comPontos.append(reaisStr.charAt(i));
            contador++;
        }
        comPontos.reverse();

        String centavosStr = (resto < 10) ? ("0" + resto) : Long.toString(resto);
        String sinal = negativo ? "-" : "";
        return sinal + "R$ " + comPontos + "," + centavosStr;
    }

    public static long parseValorCentavos(String texto) {
        if (texto == null) {
            return -1L;
        }
        String limpo = texto.trim().replace("R$", "").replace(" ", "");
        if (limpo.isEmpty() || limpo.startsWith("-")) {
            return -1L;
        }

        String parteInteira;
        String parteDecimal = "00";

        if (limpo.contains(",")) {
            // Formato brasileiro: pontos são separadores de milhar, vírgula é decimal
            int posVirgula = limpo.indexOf(',');
            if (limpo.indexOf(',', posVirgula + 1) != -1) {
                return -1L;
            }
            parteInteira = limpo.substring(0, posVirgula).replace(".", "");
            parteDecimal = limpo.substring(posVirgula + 1);
        } else if (limpo.contains(".")) {
            int posPonto = limpo.lastIndexOf('.');
            String depoisPonto = limpo.substring(posPonto + 1);
            // Se houver 1 ou 2 dígitos após o único ponto, trata como decimal (ex.: 150.50)
            if (limpo.indexOf('.') == posPonto && (depoisPonto.length() == 1 || depoisPonto.length() == 2)) {
                parteInteira = limpo.substring(0, posPonto);
                parteDecimal = depoisPonto;
            } else {
                // Caso contrário, trata os pontos como separador de milhar (ex.: 1.000)
                parteInteira = limpo.replace(".", "");
            }
        } else {
            parteInteira = limpo;
        }

        if (parteInteira.isEmpty()) {
            parteInteira = "0";
        }
        if (parteDecimal.length() == 1) {
            parteDecimal = parteDecimal + "0";
        } else if (parteDecimal.length() != 2) {
            return -1L;
        }

        for (int i = 0; i < parteInteira.length(); i++) {
            if (!Character.isDigit(parteInteira.charAt(i))) {
                return -1L;
            }
        }
        for (int i = 0; i < parteDecimal.length(); i++) {
            if (!Character.isDigit(parteDecimal.charAt(i))) {
                return -1L;
            }
        }

        try {
            long reais = Long.parseLong(parteInteira);
            long centavos = Long.parseLong(parteDecimal);
            return Math.addExact(Math.multiplyExact(reais, 100L), centavos);
        } catch (NumberFormatException | ArithmeticException e) {
            return -1L;
        }
    }

    private static String formatarInstante(long instanteMs) {
        LocalDateTime dataHora = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(instanteMs), ZoneId.systemDefault());
        return dataHora.format(FORMATO_DATA);
    }
}