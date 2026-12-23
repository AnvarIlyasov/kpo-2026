from flask import Flask, abort

from contracts import REQUESTS, RESULTS, positive_amount, request_data, user_header, uuid_string
from messaging import enqueue, start_worker
from storage import Database


MAX_BALANCE = 2**63 - 1


def save_request(db, event):
    order_id = uuid_string(event.get("orderId"))
    user_id = uuid_string(event.get("userId"))
    amount = positive_amount(event.get("amount"))
    with db.session(write=True) as connection:
        connection.execute(
            "INSERT INTO inbox (order_id, user_id, amount) VALUES (?, ?, ?) "
            "ON CONFLICT (order_id) DO NOTHING",
            (order_id, user_id, amount),
        )


def process_inbox(db):
    for _ in range(20):
        with db.session(write=True) as connection:
            payment = connection.execute(
                "SELECT order_id, user_id, amount FROM inbox WHERE processed = 0 LIMIT 1"
            ).fetchone()
            if payment is None:
                return
            debit = connection.execute(
                "UPDATE accounts SET balance = balance - ? WHERE user_id = ? AND balance >= ?",
                (payment["amount"], payment["user_id"], payment["amount"]),
            )
            enqueue(connection, {
                "orderId": payment["order_id"],
                "outcome": "PAID" if debit.rowcount else "DECLINED",
            })
            connection.execute(
                "UPDATE inbox SET processed = 1 WHERE order_id = ?", (payment["order_id"],)
            )


def create_app():
    app = Flask(__name__)
    db = Database("payments")

    @app.post("/accounts")
    def create_account():
        user_id = user_header()
        with db.session(write=True) as connection:
            created = connection.execute(
                "INSERT INTO accounts VALUES (?, 0) ON CONFLICT (user_id) DO NOTHING",
                (user_id,),
            )
            if not created.rowcount:
                abort(409, description="Account already exists")
        return {"userId": user_id, "balance": 0}, 201

    @app.post("/accounts/top-up")
    def top_up():
        user_id = user_header()
        _, amount = request_data()
        with db.session(write=True) as connection:
            updated = connection.execute(
                "UPDATE accounts SET balance = balance + ? "
                "WHERE user_id = ? AND balance <= ? RETURNING balance",
                (amount, user_id, MAX_BALANCE - amount),
            ).fetchone()
            if updated is None:
                exists = connection.execute(
                    "SELECT 1 FROM accounts WHERE user_id = ?", (user_id,)
                ).fetchone()
                if exists is None:
                    abort(404, description="Account not found")
                abort(400, description="Balance limit exceeded")
        return {"userId": user_id, "balance": updated["balance"]}

    @app.get("/accounts/balance")
    def read_balance():
        user_id = user_header()
        with db.session() as connection:
            account = connection.execute(
                "SELECT balance FROM accounts WHERE user_id = ?", (user_id,)
            ).fetchone()
        if account is None:
            abort(404, description="Account not found")
        return {"userId": user_id, "balance": account["balance"]}

    start_worker(db, REQUESTS, RESULTS, save_request, process_inbox)
    return app
