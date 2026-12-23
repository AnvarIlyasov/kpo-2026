from uuid import uuid4

from flask import Flask, abort

from contracts import InvalidEvent, REQUESTS, RESULTS, request_data, user_header, uuid_string
from messaging import enqueue, start_worker
from storage import Database


def apply_result(db, event):
    order_id = uuid_string(event.get("orderId"))
    outcome = event.get("outcome")
    if outcome not in ("PAID", "DECLINED"):
        raise InvalidEvent("Unknown payment outcome")
    status = "FINISHED" if outcome == "PAID" else "CANCELLED"

    with db.session(write=True) as connection:
        updated = connection.execute(
            "UPDATE orders SET status = ? WHERE id = ? AND status = 'NEW'",
            (status, order_id),
        )
        if not updated.rowcount:
            previous = connection.execute(
                "SELECT status FROM orders WHERE id = ?", (order_id,)
            ).fetchone()
            if previous is None or previous["status"] != status:
                raise InvalidEvent("Unexpected result for order")


def create_app():
    app = Flask(__name__)
    db = Database("orders")

    @app.post("/orders")
    def create_order():
        user_id = user_header()
        data, amount = request_data()
        description = data.get("description")
        if not isinstance(description, str) or not description.strip() or len(description) > 500:
            abort(400, description="description must contain 1–500 characters")

        order = {
            "id": str(uuid4()), "userId": user_id, "amount": amount,
            "description": description, "status": "NEW",
        }
        with db.session(write=True) as connection:
            connection.execute(
                "INSERT INTO orders VALUES (:id, :userId, :amount, :description, :status)",
                order,
            )
            enqueue(connection, {"orderId": order["id"], "userId": user_id, "amount": amount})
        return order, 202, {"Location": f"/orders/{order['id']}"}

    @app.get("/orders")
    def list_orders():
        user_id = user_header()
        with db.session() as connection:
            rows = connection.execute(
                'SELECT id, user_id AS "userId", amount, description, status '
                "FROM orders WHERE user_id = ? ORDER BY rowid",
                (user_id,),
            ).fetchall()
        return [dict(order) for order in rows]

    @app.get("/orders/<uuid:order_id>")
    def read_order(order_id):
        user_id = user_header()
        with db.session() as connection:
            order = connection.execute(
                'SELECT id, user_id AS "userId", amount, description, status '
                "FROM orders WHERE id = ? AND user_id = ?",
                (str(order_id), user_id),
            ).fetchone()
        if order is None:
            abort(404)
        return dict(order)

    start_worker(db, RESULTS, REQUESTS, apply_result)
    return app
