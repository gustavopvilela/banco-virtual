package sistdist.banco.comum;

import java.io.Serializable;

public record Resposta<T>(boolean ok, String mensagem, T valor) implements Serializable {

    public static <T> Resposta<T> sucesso(T valor) {
        return new Resposta<>(true, null, valor);
    }

    public static <T> Resposta<T> falha(String mensagem) {
        return new Resposta<>(false, mensagem, null);
    }
}
