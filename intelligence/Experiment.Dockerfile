FROM procurement-qa30-encoder:local
USER root
HEALTHCHECK NONE
COPY requirements-experiment.lock /tmp/requirements-experiment.lock
RUN --mount=type=bind,source=wheels,target=/wheels python -m pip install --no-cache-dir --no-index --find-links=/wheels --only-binary=:all: --no-compile -r /tmp/requirements-experiment.lock && python -m pip check
ENV MPLCONFIGDIR=/tmp/mpl MKL_NUM_THREADS=1
USER 10001:10001
CMD ["python", "-m", "intelligence.experiments.select"]
