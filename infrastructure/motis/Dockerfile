FROM alpine@sha256:28bd5fe8b56d1bd048e5babf5b10710ebe0bae67db86916198a6eec434943f8b
COPY --chmod=0755 motis /motis
COPY --chmod=0755 tiles-profiles /tiles-profiles
USER 10001:10001
RUN test -x /motis && test -r /tiles-profiles/full.lua
ENTRYPOINT ["/motis"]
