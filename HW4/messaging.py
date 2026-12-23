import json
import logging
import os
import sqlite3
import time
from threading import Thread

import pika

from contracts import InvalidEvent, REQUESTS, RESULTS


def enqueue(connection, event):
    connection.execute("INSERT INTO outbox (body) VALUES (?)", (json.dumps(event),))


def publish(db, channel, outgoing_queue):
    with db.session() as connection:
        batch = connection.execute("SELECT id, body FROM outbox ORDER BY id LIMIT 20").fetchall()
    for entry in batch:
        channel.basic_publish(
            exchange="",
            routing_key=outgoing_queue,
            body=entry["body"].encode(),
            mandatory=True,
            properties=pika.BasicProperties(content_type="application/json", delivery_mode=2),
        )
        with db.session(write=True) as connection:
            connection.execute("DELETE FROM outbox WHERE id = ?", (entry["id"],))


def receive(db, channel, queue, handler):
    for _ in range(20):
        delivery, _, body = channel.basic_get(queue, auto_ack=False)
        if delivery is None:
            return
        try:
            try:
                event = json.loads(body)
            except ValueError as error:
                raise InvalidEvent("Invalid event JSON") from error
            if not isinstance(event, dict):
                raise InvalidEvent("Expected an event object")
            handler(db, event)
        except InvalidEvent as error:
            logging.warning("Rejected message from %s: %s", queue, error)
            channel.basic_reject(delivery.delivery_tag, requeue=False)
        else:
            channel.basic_ack(delivery.delivery_tag)


def run_worker(db, incoming_queue, outgoing_queue, handler, process_inbox):
    parameters = pika.URLParameters(
        os.environ.get("BROKER_URL", "amqp://market:market@localhost:5672/%2F")
    )
    parameters.socket_timeout = 5
    parameters.blocked_connection_timeout = 5

    while True:
        try:
            with pika.BlockingConnection(parameters) as broker:
                channel = broker.channel()
                for queue in (REQUESTS, RESULTS):
                    channel.queue_declare(queue, durable=True)
                channel.confirm_delivery()
                while True:
                    receive(db, channel, incoming_queue, handler)
                    if process_inbox is not None:
                        process_inbox(db)
                    publish(db, channel, outgoing_queue)
                    broker.process_data_events(time_limit=0.2)
        except (pika.exceptions.AMQPError, OSError, sqlite3.Error):
            logging.exception("Message worker will retry")
            time.sleep(1)


def start_worker(db, incoming_queue, outgoing_queue, handler, process_inbox=None):
    Thread(
        target=run_worker,
        args=(db, incoming_queue, outgoing_queue, handler, process_inbox),
        daemon=True,
    ).start()
