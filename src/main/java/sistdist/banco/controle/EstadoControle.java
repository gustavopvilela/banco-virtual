package sistdist.banco.controle;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;

/**
 * Estado guardado por cada réplica da camada de controle: clientes online
 * (token -> conta), último UID de conta gerado e versão.
 *
 * <p>A versão é o número de atualizações aplicadas. Como todas as réplicas
 * aplicam as atualizações na mesma ordem total, uma réplica com versão
 * {@code k} aplicou exatamente as {@code k} primeiras atualizações da
 * sequência; logo, a maior versão é sempre o estado mais atual.
 *
 * <p>Esta classe não é thread-safe; o acesso é protegido por
 * {@link EstadoReplicado}.
 */
final class EstadoControle implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Quantos ids de atualizações recentes ficam guardados para descartar repetições. */
    private static final int LIMITE_RECENTES = 2000;

    private final HashMap<String, Long> sessoes = new HashMap<>();
    private final LinkedHashSet<String> recentes = new LinkedHashSet<>();
    private long ultimoUid;
    private long versao;

    /** Aplica a atualização. Devolve {@code false} se ela já tinha sido aplicada. */
    boolean aplica(Atualizacao a) {
        if (!recentes.add(a.id())) {
            return false;
        }
        if (recentes.size() > LIMITE_RECENTES) {
            Iterator<String> it = recentes.iterator();
            it.next();
            it.remove();
        }
        switch (a.tipo()) {
            case ABRE_SESSAO -> sessoes.put(a.token(), a.valor());
            case ENCERRA_SESSAO -> sessoes.remove(a.token());
            case NOVO_UID -> ultimoUid = Math.max(ultimoUid, a.valor());
        }
        versao++;
        return true;
    }

    Long contaDaSessao(String token) {
        return token == null ? null : sessoes.get(token);
    }

    int quantidadeSessoes() {
        return sessoes.size();
    }

    long ultimoUid() {
        return ultimoUid;
    }

    long versao() {
        return versao;
    }

    String resumo() {
        return "versão " + versao + ", " + sessoes.size() + " sessões, último UID " + ultimoUid;
    }

    byte[] serializa() {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(this);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("falha ao serializar o estado do controle", e);
        }
    }

    static EstadoControle desserializa(byte[] dados) throws IOException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(dados))) {
            return (EstadoControle) in.readObject();
        } catch (ClassNotFoundException e) {
            throw new IOException(e);
        }
    }
}
