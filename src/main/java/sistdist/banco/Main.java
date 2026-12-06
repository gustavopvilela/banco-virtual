package sistdist.banco;

import java.lang.reflect.InvocationTargetException;
import java.util.Map;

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
        try {
            Class.forName(classe).getMethod("iniciar").invoke(null);
        } catch (ClassNotFoundException e) {
            System.out.println("Papel \"" + papel + "\" ainda não implementado (" + classe + ")");
        } catch (InvocationTargetException e) {
            throw (e.getCause() instanceof Exception ex) ? ex : e;
        }
    }

    private static void portaMulticastPadrao(String porta) {
        if (System.getProperty(PORTA_MULTICAST) == null) {
            System.setProperty(PORTA_MULTICAST, porta);
        }
    }
}
