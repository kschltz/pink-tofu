# Pink Tofu MCP server (stdio JSON-RPC)
#
# Build:  docker build -t pink-tofu .
# Run:    docker run --rm -i -v pink-tofu-vault:/vault pink-tofu
#
# MCP clients must attach to container stdin/stdout (stdio transport).

FROM clojure:temurin-21-tools-deps-bookworm AS deps

WORKDIR /app

# Prefetch dependencies (layer-cached until deps.edn changes)
COPY deps.edn ./
RUN clj -P -M:mcp

# ---------------------------------------------------------------------------
FROM clojure:temurin-21-tools-deps-bookworm AS runtime

# git: LocalGit protocol impl; tini: proper PID 1 signal handling for stdio
RUN apt-get update \
    && apt-get install -y --no-install-recommends git tini \
    && rm -rf /var/lib/apt/lists/*

# Non-root user; vault data lives on a mounted volume
RUN useradd --create-home --uid 10001 --shell /usr/sbin/nologin tofu \
    && mkdir -p /vault /app \
    && chown -R tofu:tofu /vault /app

WORKDIR /app

# Reuse cached Maven/gitlibs from deps stage
COPY --from=deps --chown=tofu:tofu /root/.m2 /home/tofu/.m2
COPY --from=deps --chown=tofu:tofu /root/.gitlibs /home/tofu/.gitlibs

COPY --chown=tofu:tofu deps.edn ./
COPY --chown=tofu:tofu src ./src

USER tofu

ENV HOME=/home/tofu \
    JAVA_TOOL_OPTIONS="-Djava.awt.headless=true" \
    PINK_TOFU_VAULT=/vault

# Warm the classpath once as the runtime user (writes under $HOME)
RUN clj -P -M:mcp

# No TCP port — MCP is stdio-only in this image.

ENTRYPOINT ["/usr/bin/tini", "--"]
CMD ["clj", "-M:mcp"]
