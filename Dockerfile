FROM python:3.10-slim-bookworm AS prism-builder

ENV DEBIAN_FRONTEND=noninteractive
ENV JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        bash \
        build-essential \
        ca-certificates \
        g++ \
        gcc \
        make \
        openjdk-17-jdk-headless \
        perl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /opt/sharp

COPY cudd/ ./cudd/
COPY prism/ ./prism/

RUN find /opt/sharp/prism \
        \( -type d \( -name .idea -o -name .vscode -o -name __pycache__ \) -prune \) \
        -exec rm -rf {} + \
    && find /opt/sharp/prism \
        -type f \( -name 'SKILL.md' -o -name '*.pyc' -o -name '*.pyo' -o -name '*.pyd' \) \
        -delete

WORKDIR /opt/sharp/prism

RUN make JAVA_DIR="$JAVA_HOME" -j"$(nproc)" \
    && ./install.sh silent \
    && mkdir -p /opt/sharp/prism-runtime \
    && cp -a /opt/sharp/prism/bin /opt/sharp/prism-runtime/ \
    && cp -a /opt/sharp/prism/classes /opt/sharp/prism-runtime/ \
    && cp -a /opt/sharp/prism/dtds /opt/sharp/prism-runtime/ \
    && cp -a /opt/sharp/prism/lib /opt/sharp/prism-runtime/ \
    && find /opt/sharp/prism-runtime/lib \
        -type f \( -name '*-javadoc.jar' -o -name '*-sources.jar' -o -name 'junit-platform-console-standalone.jar' -o -name 'README.md' \) \
        -delete

FROM python:3.10-slim-bookworm AS sharp-python-builder

ENV DEBIAN_FRONTEND=noninteractive
ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        bash \
        build-essential \
        gcc \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /opt/sharp/app

COPY SHARP-Planner/src/sharp-requirements.txt /tmp/sharp-requirements.txt
RUN pip install --no-cache-dir -r /tmp/sharp-requirements.txt \
    && pip install --no-cache-dir nuitka

COPY SHARP-Planner/src/ /opt/sharp/app/
COPY docker-bin/ /opt/sharp/docker-bin/

RUN find /opt/sharp/app \
        \( -type d \( -name .idea -o -name .vscode -o -name __pycache__ \) -prune \) \
        -exec rm -rf {} + \
    && mkdir -p /opt/sharp/build/modules \
    && mkdir -p /opt/sharp/runtime/app/api /opt/sharp/runtime/app/planner /opt/sharp/runtime/app/tools \
        /opt/sharp/runtime/app/restapi /opt/sharp/runtime/app/static /opt/sharp/runtime/app/schemas /opt/sharp/runtime/app/bin

RUN python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/api/main_sharp.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/planner/sharp_runner.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/planner/sharp_config.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/transform_tts_to_prism.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/generate_full_prism_model.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/generate_trace_from_policy.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/export_prism_trace_to_tts_plan.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/generate_corrected_demo_plan.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/grid_geometry.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/tools/validate_json.py \
    && python3 -m nuitka --module --output-dir=/opt/sharp/build/modules /opt/sharp/app/restapi/model.py

RUN cp /opt/sharp/build/modules/main_sharp*.so /opt/sharp/runtime/app/api/ \
    && cp /opt/sharp/build/modules/sharp_runner*.so /opt/sharp/runtime/app/planner/ \
    && cp /opt/sharp/build/modules/sharp_config*.so /opt/sharp/runtime/app/planner/ \
    && cp /opt/sharp/build/modules/transform_tts_to_prism*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/generate_full_prism_model*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/generate_trace_from_policy*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/export_prism_trace_to_tts_plan*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/generate_corrected_demo_plan*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/grid_geometry*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/validate_json*.so /opt/sharp/runtime/app/tools/ \
    && cp /opt/sharp/build/modules/model*.so /opt/sharp/runtime/app/restapi/ \
    && cp /opt/sharp/app/restapi/__init__.py /opt/sharp/runtime/app/restapi/ \
    && cp -r /opt/sharp/app/static/. /opt/sharp/runtime/app/static/ \
    && cp -r /opt/sharp/app/schemas/. /opt/sharp/runtime/app/schemas/ \
    && cp /opt/sharp/docker-bin/* /opt/sharp/runtime/app/bin/ \
    && chmod +x /opt/sharp/runtime/app/bin/*

FROM python:3.10-slim-bookworm

ENV DEBIAN_FRONTEND=noninteractive
ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1
ENV PRISM_HOME=/opt/sharp/prism
ENV SHARP_APP_ROOT=/app
ENV SHARP_BIN_DIR=/app/bin
ENV SHARP_UPLOAD_ROOT=/var/lib/sharp/uploads

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        bash \
        ca-certificates \
        openjdk-17-jre-headless \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY SHARP-Planner/src/sharp-requirements.txt /tmp/sharp-requirements.txt
RUN pip install --no-cache-dir -r /tmp/sharp-requirements.txt

RUN mkdir -p /app/api /app/planner /app/tools /app/restapi /app/static /app/schemas /app/bin

COPY --from=sharp-python-builder /opt/sharp/runtime/app/ /app/
COPY --from=prism-builder /opt/sharp/prism-runtime /opt/sharp/prism
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh

RUN chmod +x /usr/local/bin/docker-entrypoint.sh \
    && mkdir -p /var/lib/sharp/uploads

EXPOSE 8001

VOLUME ["/var/lib/sharp/uploads"]

ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
