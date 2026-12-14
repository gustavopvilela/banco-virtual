package sistdist.banco.comum;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.nio.charset.StandardCharsets;
import java.rmi.ConnectException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Descobre sozinho os endereços de rede, sem que o usuário informe IPs.
 *
 * <ul>
 *   <li>{@link #ipLocal()}: escolhe o IP desta máquina na rede local. O RMI (nos stubs)
 *       e o JGroups (bind_addr) passam a usar a mesma placa de rede.</li>
 *   <li>{@link #localizarServidorDeNomes()}: pergunta por multicast UDP onde está o
 *       servidor de nomes; ele responde com um datagrama unicast, e o remetente da
 *       resposta é o endereço do servidor.</li>
 * </ul>
 */
public final class Rede {

    /** Grupo e porta da descoberta do servidor de nomes (o JGroups usa 239.8.8.8 e as portas 45601 a 45603). */
    public static final String GRUPO_DESCOBERTA = "239.8.8.9";
    public static final int PORTA_DESCOBERTA = 45600;

    private static final String PERGUNTA = "BANCO-VIRTUAL: onde esta o servidor de nomes?";
    private static final String RESPOSTA = "BANCO-VIRTUAL: servidor de nomes aqui";
    private static final int TTL = 8;
    private static final int TENTATIVAS = 3;
    private static final int ESPERA_MS = 500;

    /** Endereço usado só para a consulta de rota: nenhum pacote é enviado (RFC 5737, TEST-NET-1). */
    private static final String DESTINO_ROTA = "192.0.2.1";

    /** Placas que quase nunca são a rede local entre as máquinas. */
    private static final String[] PLACAS_VIRTUAIS = {
            "virtual", "vmware", "vbox", "hyper-v", "vethernet", "docker", "wsl",
            "tap", "tun", "vpn", "tailscale", "zerotier", "hamachi", "bluetooth"};

    private static InetAddress ipLocal;
    private static volatile String hostNomes;

    private Rede() {}

    // IP desta máquina ----------------------------------------------------------------

    /**
     * IP desta máquina na rede local. Ordem de preferência: o IP da placa da rota padrão
     * (a que o sistema usaria para sair da máquina), depois um IP privado de placa
     * física, depois qualquer IPv4 de placa ativa, e por fim 127.0.0.1 (máquina sem rede).
     */
    public static synchronized InetAddress ipLocal() {
        if (ipLocal == null) {
            ipLocal = escolheIpLocal();
        }
        return ipLocal;
    }

    private static InetAddress escolheIpLocal() {
        List<InetAddress> candidatos = ipsDePlacasFisicas();
        InetAddress daRota = ipDaRotaPadrao();
        if (daRota != null && candidatos.contains(daRota)) {
            return daRota;
        }
        for (InetAddress ip : candidatos) {
            if (ip.isSiteLocalAddress()) {
                return ip;
            }
        }
        if (!candidatos.isEmpty()) {
            return candidatos.get(0);
        }
        return InetAddress.getLoopbackAddress();
    }

    /** Pergunta ao sistema qual IP de origem ele usaria para sair da máquina. */
    private static InetAddress ipDaRotaPadrao() {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName(DESTINO_ROTA), 9);
            InetAddress ip = s.getLocalAddress();
            return ip instanceof Inet4Address && !ip.isAnyLocalAddress() ? ip : null;
        } catch (IOException | RuntimeException e) {
            return null; // sem rota padrão
        }
    }

    private static List<InetAddress> ipsDePlacasFisicas() {
        List<InetAddress> ips = new ArrayList<>();
        for (NetworkInterface placa : placasAtivas()) {
            try {
                if (placa.isLoopback() || placa.isPointToPoint() || placa.isVirtual() || pareceVirtual(placa)) {
                    continue;
                }
            } catch (SocketException e) {
                continue;
            }
            for (InetAddress ip : Collections.list(placa.getInetAddresses())) {
                if (ip instanceof Inet4Address && !ip.isLinkLocalAddress() && !ip.isLoopbackAddress()) {
                    ips.add(ip);
                }
            }
        }
        return ips;
    }

    private static boolean pareceVirtual(NetworkInterface placa) {
        String nome = (placa.getName() + " " + placa.getDisplayName()).toLowerCase(Locale.ROOT);
        for (String marca : PLACAS_VIRTUAIS) {
            if (nome.contains(marca)) {
                return true;
            }
        }
        return false;
    }

    private static List<NetworkInterface> placasAtivas() {
        List<NetworkInterface> placas = new ArrayList<>();
        try {
            for (NetworkInterface placa : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (placa.isUp()) {
                    placas.add(placa);
                }
            }
        } catch (SocketException e) {
            // sem acesso à lista de placas: segue com a lista vazia
        }
        return placas;
    }

    // Servidor de nomes ----------------------------------------------------------------

    /**
     * Endereço do servidor de nomes: o valor de -Dbanco.nomes, se foi dado, ou o
     * descoberto por multicast (guardado até {@link #esquecerServidorDeNomes()}).
     */
    public static String localizarServidorDeNomes() throws ConnectException {
        String fixo = System.getProperty("banco.nomes");
        if (fixo != null && !fixo.isBlank()) {
            return fixo;
        }
        String h = hostNomes;
        if (h == null) {
            h = perguntaPorMulticast();
            if (h == null) {
                throw new ConnectException("servidor de nomes não encontrado na rede (nenhuma resposta ao multicast "
                        + GRUPO_DESCOBERTA + ":" + PORTA_DESCOBERTA + ")");
            }
            hostNomes = h;
        }
        return h;
    }

    /** Chamado quando o servidor de nomes deixa de responder: a próxima busca pergunta de novo. */
    public static void esquecerServidorDeNomes() {
        hostNomes = null;
    }

    /** Último endereço conhecido do servidor de nomes, só para mensagens. */
    public static String servidorDeNomesConhecido() {
        String fixo = System.getProperty("banco.nomes");
        if (fixo != null && !fixo.isBlank()) {
            return fixo;
        }
        String h = hostNomes;
        return h != null ? h : "ainda não localizado";
    }

    private static String perguntaPorMulticast() {
        byte[] pergunta = PERGUNTA.getBytes(StandardCharsets.UTF_8);
        try (MulticastSocket s = new MulticastSocket(0)) {
            s.setTimeToLive(TTL);
            NetworkInterface placa = NetworkInterface.getByInetAddress(ipLocal());
            if (placa != null) {
                s.setOption(StandardSocketOptions.IP_MULTICAST_IF, placa);
            }
            s.setSoTimeout(ESPERA_MS);
            InetAddress grupo = InetAddress.getByName(GRUPO_DESCOBERTA);
            byte[] buffer = new byte[256];
            for (int i = 0; i < TENTATIVAS; i++) {
                // Também por unicast a esta máquina: acha um servidor local mesmo sem rede.
                s.send(new DatagramPacket(pergunta, pergunta.length,
                        InetAddress.getLoopbackAddress(), PORTA_DESCOBERTA));
                try {
                    s.send(new DatagramPacket(pergunta, pergunta.length, grupo, PORTA_DESCOBERTA));
                } catch (IOException e) {
                    // placa sem multicast: fica só a pergunta local
                }
                long limite = System.currentTimeMillis() + ESPERA_MS;
                while (System.currentTimeMillis() < limite) {
                    DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                    try {
                        s.receive(p);
                    } catch (SocketTimeoutException e) {
                        break;
                    }
                    String texto = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    if (texto.equals(RESPOSTA)) {
                        return p.getAddress().getHostAddress();
                    }
                }
            }
        } catch (IOException e) {
            // sem rede utilizável: trata como servidor não encontrado
        }
        return null;
    }

    /**
     * Inicia, numa thread daemon, o atendimento às perguntas de descoberta. Escuta o grupo
     * em todas as placas ativas com multicast, para responder seja qual for a placa do
     * outro lado.
     */
    public static void responderDescoberta() throws IOException {
        MulticastSocket s = new MulticastSocket(PORTA_DESCOBERTA);
        InetSocketAddress grupo = new InetSocketAddress(InetAddress.getByName(GRUPO_DESCOBERTA), 0);
        int placas = 0;
        for (NetworkInterface placa : placasAtivas()) {
            try {
                if (placa.supportsMulticast()) {
                    s.joinGroup(grupo, placa);
                    placas++;
                }
            } catch (IOException e) {
                // placa sem IPv4 ou que recusa o grupo: segue com as outras
            }
        }
        if (placas == 0) {
            System.err.println("[nomes] nenhuma placa de rede aceitou o grupo de descoberta;"
                    + " só processos desta máquina vão achar o servidor de nomes");
        }
        Thread t = new Thread(() -> atende(s), "descoberta-nomes");
        t.setDaemon(true);
        t.start();
    }

    private static void atende(MulticastSocket s) {
        byte[] buffer = new byte[256];
        byte[] resposta = RESPOSTA.getBytes(StandardCharsets.UTF_8);
        while (!s.isClosed()) {
            try {
                DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                s.receive(p);
                String texto = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                if (texto.equals(PERGUNTA)) {
                    s.send(new DatagramPacket(resposta, resposta.length, p.getSocketAddress()));
                }
            } catch (IOException e) {
                // pacote perdido ou resposta que não saiu: o outro lado pergunta de novo
            }
        }
    }
}
