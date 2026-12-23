FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY *.py *.sql ./
ARG SERVICE
ENV SERVICE=${SERVICE} PYTHONUNBUFFERED=1
CMD ["sh", "-c", "exec gunicorn --bind 0.0.0.0:8080 --workers 1 --threads 8 \"${SERVICE}:create_app()\""]
