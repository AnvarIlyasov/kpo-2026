from uuid import UUID

from flask import abort, request


MAX_AMOUNT = 10**12
REQUESTS = "market.payment.requested"
RESULTS = "market.payment.completed"


class InvalidEvent(ValueError):
    pass


def uuid_string(value):
    if not isinstance(value, str):
        raise InvalidEvent("Expected UUID string")
    try:
        return str(UUID(value))
    except ValueError as error:
        raise InvalidEvent("Invalid UUID") from error


def positive_amount(value):
    if type(value) is not int or not 1 <= value <= MAX_AMOUNT:
        raise InvalidEvent("amount must be an integer from 1 to 10^12 kopecks")
    return value


def user_header():
    try:
        return uuid_string(request.headers.get("X-User-Id"))
    except InvalidEvent:
        abort(400, description="user_id must contain a UUID")


def request_data():
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        abort(400, description="Expected a JSON object")
    try:
        return data, positive_amount(data.get("amount"))
    except InvalidEvent as error:
        abort(400, description=str(error))
