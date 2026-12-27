from collections.abc import Callable
from typing import Annotated
from uuid import UUID

from fastapi import Depends, FastAPI
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel, Field, StrictInt, StringConstraints

from .commerce import Commerce, CommerceError


NO_STORE = {"Cache-Control": "no-store"}
GROUP_API = "/api/group-orders"
MAX_JAVA_INTEGER = 2_147_483_647
CatalogueId = Annotated[str, StringConstraints(max_length=32, pattern=r"^[A-Za-z0-9][A-Za-z0-9_-]*$")]
InviteToken = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{43}$")]


class GroupCreate(BaseModel):
    restaurantId: CatalogueId
    budgetCap: Annotated[float, Field(ge=0, allow_inf_nan=False)] | None = None
    maxEtaMinutes: Annotated[StrictInt, Field(ge=0, le=MAX_JAVA_INTEGER)] | None = None


class GroupJoin(BaseModel):
    inviteToken: InviteToken


class GroupQuantity(BaseModel):
    quantity: Annotated[StrictInt, Field(gt=0, le=MAX_JAVA_INTEGER)]


class GroupCheckout(BaseModel):
    confirmationId: UUID


def register_group_routes(app: FastAPI, commerce: Commerce, signed_in: Callable[..., tuple[str, str]]) -> None:
    Identity = Annotated[tuple[str, str], Depends(signed_in)]

    @app.get("/genie/group-catalogue/restaurants")
    async def restaurants(identity: Identity) -> JSONResponse:
        profile = await commerce.profile(identity[0])
        data = await commerce.request(identity[0], "GET", "/api/restaurants", params={"city": profile["city"]})
        return JSONResponse(data, headers=NO_STORE)

    @app.get("/genie/group-catalogue/restaurants/{restaurant_id}/menu")
    async def menu(restaurant_id: CatalogueId, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "GET", f"/api/restaurants/{restaurant_id}/menu")
        return JSONResponse(data, headers=NO_STORE)

    @app.post("/genie/group-orders", status_code=201)
    async def create(body: GroupCreate, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "POST", GROUP_API, body=body.model_dump(exclude_none=True))
        return JSONResponse(data, status_code=201, headers=NO_STORE)

    @app.post("/genie/group-orders/join")
    async def join(body: GroupJoin, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "POST", f"{GROUP_API}/join", body=body.model_dump())
        return JSONResponse(data, headers=NO_STORE)

    @app.get("/genie/group-orders/{group_id}")
    async def view(group_id: UUID, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "GET", f"{GROUP_API}/{group_id}")
        return JSONResponse(data, headers=NO_STORE)

    @app.put("/genie/group-orders/{group_id}/items/{dish_id}")
    async def set_item(group_id: UUID, dish_id: CatalogueId, body: GroupQuantity, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "PUT", f"{GROUP_API}/{group_id}/items/{dish_id}", body=body.model_dump())
        return JSONResponse(data, headers=NO_STORE)

    @app.delete("/genie/group-orders/{group_id}/items/{dish_id}")
    async def delete_item(group_id: UUID, dish_id: CatalogueId, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "DELETE", f"{GROUP_API}/{group_id}/items/{dish_id}")
        return JSONResponse(data, headers=NO_STORE)

    @app.delete("/genie/group-orders/{group_id}/invite", status_code=204)
    async def revoke_invite(group_id: UUID, identity: Identity) -> Response:
        await commerce.request(identity[0], "DELETE", f"{GROUP_API}/{group_id}/invite")
        return Response(status_code=204, headers=NO_STORE)

    @app.post("/genie/group-orders/{group_id}/preview")
    async def preview(group_id: UUID, identity: Identity) -> JSONResponse:
        data = await commerce.request(identity[0], "POST", f"{GROUP_API}/{group_id}/preview")
        return JSONResponse(data, headers=NO_STORE)

    @app.post("/genie/group-orders/checkout", status_code=201)
    async def checkout(body: GroupCheckout, identity: Identity) -> JSONResponse:
        try:
            data = await commerce.request(identity[0], "POST", "/api/orders", body=body.model_dump(mode="json"))
        except CommerceError as error:
            if error.status != 409 or error.code != "RECONFIRM_REQUIRED":
                raise
            return JSONResponse({"code": error.code, "message": str(error),
                                 "confirmationId": error.data.get("confirmationId"),
                                 "expiresAt": error.data.get("expiresAt")}, status_code=409, headers=NO_STORE)
        return JSONResponse(data, status_code=201, headers=NO_STORE)
