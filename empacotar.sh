#!/usr/bin/env bash
set -euo pipefail

ARQUIVO_ZIP="banco-virtual-entrega.zip"
DIR_TEMP="dist/banco-virtual"

echo "==> 1. Compilando o projeto Java..."
if [ -x "./mvnw" ]; then
    ./mvnw clean package
else
    mvn clean package
fi

echo "==> 2. Compilando o relatório LaTeX (se pdflatex estiver disponível)..."
if command -v pdflatex >/dev/null 2>&1 && [ -s "relatorio/relatorio.tex" ]; then
    if (
        cd relatorio
        pdflatex -interaction=nonstopmode relatorio.tex >/dev/null
        pdflatex -interaction=nonstopmode relatorio.tex >/dev/null
    ); then
        echo "    PDF gerado em relatorio/relatorio.pdf"
    else
        echo "    Aviso: pdflatex falhou; veja relatorio/relatorio.log"
    fi
else
    echo "    Aviso: pdflatex não encontrado ou relatorio/relatorio.tex vazio; mantendo PDF existente (se houver)."
fi

echo "==> 3. Montando estrutura limpa para empacotamento..."
rm -rf dist "$ARQUIVO_ZIP"
mkdir -p "$DIR_TEMP/target" "$DIR_TEMP/relatorio"

cp -r src "$DIR_TEMP/"
cp pom.xml "$DIR_TEMP/"
cp banco.sh "$DIR_TEMP/"
chmod +x "$DIR_TEMP/banco.sh"
cp banco.bat "$DIR_TEMP/"
cp LEIAME.txt "$DIR_TEMP/"
cp src/main/resources/banco-jgroups.xml "$DIR_TEMP/banco-jgroups.xml"

cp -r target/classes "$DIR_TEMP/target/"
cp target/banco-virtual.jar "$DIR_TEMP/target/"

if [ -f "relatorio/relatorio.pdf" ]; then
    cp relatorio/relatorio.pdf "$DIR_TEMP/relatorio/"
fi
cp relatorio/*.tex "$DIR_TEMP/relatorio/" 2>/dev/null || true
cp relatorio/roteiro.txt "$DIR_TEMP/relatorio/" 2>/dev/null || true

echo "==> 4. Gerando arquivo compactado $ARQUIVO_ZIP..."
(
    cd dist
    zip -rq "../$ARQUIVO_ZIP" banco-virtual
)

rm -rf dist
echo "==> Concluído! Pacote gerado com sucesso: $ARQUIVO_ZIP"