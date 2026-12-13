package sistdist.banco.controle;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * Persistência do estado do controle em {@code dados/controle-<réplica>.bin}.
 * A gravação é feita num arquivo temporário que depois é renomeado de forma
 * atômica, então um {@code kill -9} no meio da escrita nunca deixa um arquivo
 * pela metade: fica o anterior ou o novo.
 */
final class ArquivoDeEstado {

    private final Path arquivo;
    private final Path temporario;

    ArquivoDeEstado(String replica) {
        this.arquivo = Paths.get("dados", "controle-" + replica + ".bin");
        this.temporario = Paths.get("dados", "controle-" + replica + ".bin.tmp");
    }

    Path caminho() {
        return arquivo;
    }

    EstadoControle carrega() {
        if (!Files.exists(arquivo)) {
            return new EstadoControle();
        }
        try {
            return EstadoControle.desserializa(Files.readAllBytes(arquivo));
        } catch (IOException | RuntimeException e) {
            ServidorControle.log("não foi possível ler " + arquivo + " (" + e + "); começando com estado vazio");
            return new EstadoControle();
        }
    }

    void grava(byte[] conteudo) {
        try {
            Files.createDirectories(arquivo.getParent());
            Files.write(temporario, conteudo);
            try {
                Files.move(temporario, arquivo, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporario, arquivo, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            ServidorControle.log("falha ao gravar " + arquivo + ": " + e);
        }
    }
}
