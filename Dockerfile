# syntax=docker/dockerfile:1

# Build natively on the runner and cross-compile, so multi-arch images need no emulation.
FROM --platform=$BUILDPLATFORM golang:1.27-alpine AS build
WORKDIR /src
COPY server/ ./
ARG TARGETOS TARGETARCH
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
    go build -trimpath -ldflags="-s -w" -o /out/server . \
 && mkdir -p /out/data

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/server /server
# Named volumes inherit this ownership, so the non-root user can store reports.
COPY --from=build --chown=65532:65532 /out/data /data
# The released APK is part of the image: uploads can never change what the unit is offered.
COPY releases/ /releases/
ENV ADDR=:8080 DATA_DIR=/data RELEASES_DIR=/releases
EXPOSE 8080
VOLUME /data
USER 65532:65532
HEALTHCHECK --interval=30s --timeout=5s --start-period=5s --retries=3 CMD ["/server", "-healthcheck"]
ENTRYPOINT ["/server"]
