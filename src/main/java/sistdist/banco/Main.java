package sistdist.banco;

import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import sistdist.banco.comum.Rede;

public final class Main {

    private static final String USO = "uso: java -jar banco-virtual.jar <nomes|dados|controle|gateway|cliente>";
    private static final String PORTA_MULTICAST = "banco.mcast_port";

    private static final Map<String, String> CLASSES = Map.of(
            "nomes", "sistdist.banco.nomes.ServidorDeNomes",
            "gateway", "sistdist.banco.gateway.Gateway",
            "cliente", "sistdist.banco.cliente.Cliente",
            "controle", "sistdist.banco.controle.ServidorControle",
            "dados", "sistdist.banco.dados.ServidorDados");

    private Main() {}

    public static void main(String[] args) throws Exception {
        String papel = args.length > 0 ? args[0] : "";
        String classe = CLASSES.get(papel);
        if (classe == null) {
            System.err.println(USO);
            System.exit(1);
        }
        switch (papel) {
            case "controle" -> portaMulticastPadrao("45601");
            case "dados" -> portaMulticastPadrao("45602");
            case "gateway" -> portaMulticastPadrao("45603");
            default -> { }
        }
        configurarRede(papel);
        try {
            Class.forName(classe).getMethod("iniciar").invoke(null);
        } catch (ClassNotFoundException e) {
            System.out.println("Papel \"" + papel + "\" ainda não implementado (" + classe + ")");
        } catch (InvocationTargetException e) {
            throw (e.getCause() instanceof Exception ex) ? ex : e;
        }
    }

    /**
     * Usa o mesmo IP local no RMI (endereço gravado nos stubs) e no JGroups (bind_addr).
     * O IP é escolhido sozinho por {@link Rede#ipLocal()}; -Djgroups.bind_addr ou
     * -Djava.rmi.server.hostname dados na linha de comando têm precedência.
     */
    private static void configurarRede(String papel) {
        String fixo = System.getProperty("jgroups.bind_addr");
        if (fixo == null) {
            fixo = System.getProperty("java.rmi.server.hostname");
        }
        String ip = fixo != null ? fixo : Rede.ipLocal().getHostAddress();
        if (System.getProperty("jgroups.bind_addr") == null) {
            System.setProperty("jgroups.bind_addr", ip);
        }
        if (System.getProperty("java.rmi.server.hostname") == null) {
            System.setProperty("java.rmi.server.hostname", ip);
        }
        if (!papel.equals("cliente")) {
            System.out.println("[rede] IP desta máquina: " + ip + (fixo != null ? " (informado)" : " (escolhido sozinho)"));
        }
    }

    private static void portaMulticastPadrao(String porta) {
        if (System.getProperty(PORTA_MULTICAST) == null) {
            System.setProperty(PORTA_MULTICAST, porta);
        }
    }
}
