# Rebuild with --no-cache. The updater has no access to the serving daemon's volumes.
ARG CLAMD_IMAGE
FROM ${CLAMD_IMAGE}
ENV TZ=UTC
USER 100:10001
RUN printf '%s\n' 'DatabaseOwner clamav' 'DatabaseMirror database.clamav.net' \
        'ConnectTimeout 15' 'ReceiveTimeout 60' 'MaxAttempts 2' > /tmp/refresh.conf \
    && freshclam --config-file=/tmp/refresh.conf \
    && rm -f /var/lib/clamav/freshclam.dat /tmp/refresh.conf \
    && clamscan --version
