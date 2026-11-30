# Laufzeit-Image für das Native Image, das GitHub Actions baut (siehe .github/workflows/auslieferung.yml):
#   mvn -Pnative -DskipTests native:compile  →  target/vitaplus-backend
# Basis wie der Build-Runner (ubuntu-24.04), damit die glibc-Version passt.
FROM ubuntu:24.04
RUN useradd --system --uid 10001 vitaplus
COPY target/vitaplus-backend /app/vitaplus-backend
USER vitaplus
EXPOSE 8080
# Render Free: 512 MB Arbeitsspeicher für den ganzen Container
ENTRYPOINT ["/app/vitaplus-backend", "-Xmx256m", "-Xss512k"]
