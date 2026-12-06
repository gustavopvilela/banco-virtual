package sistdist.banco;

public final class Main {

    private static final String USO = "uso: java -jar banco-virtual.jar <nomes|dados|controle|gateway|cliente>";
    private static final String PORTA_MULTICAST = "banco.mcast_port";

    private Main() {}

    public static void main(String[] args) {
        String papel = args.length > 0 ? args[0] : "";
        switch (papel) {
            case "controle" -> portaMulticastPadrao("45601");
            case "dados" -> portaMulticastPadrao("45602");
            case "nomes", "gateway", "cliente" -> { }
            default -> {
                System.err.println(USO);
                System.exit(1);
            }
        }
        System.out.println("Papel \"" + papel + "\" ainda não implementado");
    }

    private static void portaMulticastPadrao(String porta) {
        if (System.getProperty(PORTA_MULTICAST) == null) {
            System.setProperty(PORTA_MULTICAST, porta);
        }
    }
}
