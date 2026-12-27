"use strict";

const element = (id) => document.getElementById(id);
const groupPath = "/api/group-orders";
const keys = {
    token: "twiggy.group.session",
    group: "twiggy.group.current",
    invite: "twiggy.group.invitation",
    order: "twiggy.group.order",
};
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const validInvite = /^[A-Za-z0-9_-]{16,200}$/;
const currency = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const signInForm = element("sign-in-form");
const createForm = element("create-form");
const itemForm = element("item-form");
const restaurantPicker = element("restaurant-picker");
const dishPicker = element("dish-picker");
const dishQuantity = element("dish-quantity");

const state = {
    token: sessionStorage.getItem(keys.token),
    profile: null,
    pendingInvite: null,
    group: null,
    menu: null,
    sharing: readSession(keys.invite),
    preview: null,
    order: null,
    restaurantsLoaded: false,
    creating: false,
    busy: false,
};

function readSession(key) {
    try {
        return JSON.parse(sessionStorage.getItem(key));
    } catch {
        return null;
    }
}

function setNotice(message, error = false) {
    const notice = element("notice");
    notice.hidden = !message;
    notice.textContent = message;
    notice.dataset.error = String(error);
}

async function run(action) {
    if (state.busy) return;
    state.busy = true;
    setNotice("");
    render();
    try {
        await action();
    } catch (error) {
        setNotice(error.message || "The request could not be completed.", true);
    } finally {
        state.busy = false;
        render();
    }
}

class ApiError extends Error {
    constructor(status, response) {
        super(response?.message || `The request failed (HTTP ${status}).`);
        this.status = status;
        this.response = response;
    }
}

async function api(path, { method = "GET", body, auth = true } = {}) {
    const headers = { Accept: "application/json" };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (auth && state.token) headers.Authorization = `Bearer ${state.token}`;
    let response;
    try {
        response = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    } catch {
        throw new Error("Couldn’t reach Twiggy. Check your connection and try again.");
    }
    const data = response.headers.get("content-type")?.includes("application/json") ? await response.json() : null;
    if (auth && response.status === 401) {
        clearSignIn(false);
        throw new Error("Your session expired. Sign in again to continue.");
    }
    if (!response.ok) throw new ApiError(response.status, data);
    return data;
}

function clearSignIn(forgetGroup) {
    sessionStorage.removeItem(keys.token);
    if (forgetGroup) {
        sessionStorage.removeItem(keys.group);
        sessionStorage.removeItem(keys.invite);
        sessionStorage.removeItem(keys.order);
        if (!state.pendingInvite) history.replaceState(null, "", location.pathname);
    }
    state.token = null;
    state.profile = null;
    state.group = null;
    state.sharing = null;
    state.preview = null;
    state.order = null;
    state.menu = null;
    state.restaurantsLoaded = false;
    state.creating = false;
    restaurantPicker.replaceChildren(option("", "Choose a restaurant"));
    dishPicker.replaceChildren(option("", "Choose a dish"));
    signInForm.elements.password.value = "";
}

function option(value, label) {
    const choice = document.createElement("option");
    choice.value = value;
    choice.textContent = label;
    return choice;
}

function shareableUrl(token) {
    return `${location.origin}${location.pathname}#invite=${encodeURIComponent(token)}`;
}

function isHost() {
    const group = state.group;
    return !!group && group.hostUserId === (group.currentUserId ?? state.profile?.userId);
}

function isOwnItem(item) {
    return item.memberUserId === (state.group.currentUserId ?? state.profile?.userId);
}

function groupUrl(suffix = "") {
    return `${groupPath}/${encodeURIComponent(state.group.groupId)}${suffix}`;
}

function itemUrl(dishId) {
    return groupUrl(`/items/${encodeURIComponent(dishId)}`);
}

function formattedMoney(value) {
    return value == null ? "Unavailable" : currency.format(value);
}

function formattedEta(minutes) {
    return minutes == null ? "—" : `${minutes} min`;
}

async function loadRestaurants() {
    if (state.restaurantsLoaded) return;
    const restaurants = await api(`/api/restaurants?${new URLSearchParams({ city: state.profile.city })}`);
    const options = restaurants.map(({ restaurantId, restaurantName }) => option(restaurantId, restaurantName));
    restaurantPicker.replaceChildren(option("", options.length ? "Choose a restaurant" : "No open restaurants in your city"), ...options);
    state.restaurantsLoaded = true;
}

async function loadMenu(restaurantId) {
    state.menu = await api(`/api/restaurants/${encodeURIComponent(restaurantId)}/menu`);
    const options = state.menu.dishes.map((dish) => option(dish.dishId, `${dish.name} · ${formattedMoney(dish.price)}`));
    dishPicker.replaceChildren(option("", "Choose a dish"), ...options);
    dishQuantity.value = "1";
}

function setGroup(group) {
    const switched = state.group?.groupId !== group.groupId;
    if (switched || state.group?.revision !== group.revision || group.status !== "OPEN") state.preview = null;
    if (switched) {
        state.menu = null;
        state.order = null;
        dishPicker.replaceChildren(option("", "Choose a dish"));
    }
    state.group = group;
    state.creating = false;
    state.pendingInvite = null;
    sessionStorage.setItem(keys.group, group.groupId);
    history.replaceState(null, "", `${location.pathname}#group=${encodeURIComponent(group.groupId)}`);
    return switched;
}

async function openGroup(group) {
    setGroup(group);
    if (group.status === "OPEN" && state.menu?.restaurantId !== group.restaurantId) {
        await loadMenu(group.restaurantId);
    }
    const savedOrder = readSession(keys.order);
    const orderId = group.orderId ?? (savedOrder?.groupId === group.groupId ? savedOrder.orderId : null);
    if (group.status === "ORDERED" && isHost() && orderId) {
        state.order = await api(`/api/orders/${encodeURIComponent(orderId)}`);
    }
}

async function enterSignedIn() {
    state.profile = await api("/api/profile");
    if (state.pendingInvite) return;
    const params = new URLSearchParams(location.hash.slice(1));
    const groupId = params.get("group") ?? sessionStorage.getItem(keys.group);
    if (groupId && uuid.test(groupId)) {
        try {
            await openGroup(await api(`${groupPath}/${encodeURIComponent(groupId)}`));
            return;
        } catch (error) {
            if (error.status !== 403 && error.status !== 404) throw error;
            if (state.group) throw error;
            sessionStorage.removeItem(keys.group);
            history.replaceState(null, "", location.pathname);
            setNotice("This group cart isn’t available to your account.", true);
        }
    }
    state.creating = true;
    await loadRestaurants();
}

function lineElement(item, editable) {
    const line = document.createElement("li");
    line.className = "item";
    const info = document.createElement("div");
    info.className = "item-info";
    const title = document.createElement("p");
    title.className = "item-name";
    title.textContent = item.name || state.menu?.dishes.find((dish) => dish.dishId === item.dishId)?.name || item.dishId;
    const details = document.createElement("p");
    details.className = "muted";
    details.textContent = item.unitPrice == null
        ? `Quantity ${item.quantity} · Price unavailable`
        : `${item.quantity} × ${formattedMoney(item.unitPrice)}`;
    info.append(title, details);
    line.append(info);

    if (!editable) {
        const total = document.createElement("strong");
        total.textContent = formattedMoney(item.total);
        line.append(total);
        return line;
    }

    const actions = document.createElement("div");
    actions.className = "item-actions";
    const edit = document.createElement("button");
    edit.type = "button";
    edit.className = "button button-secondary";
    edit.textContent = "Edit";
    edit.setAttribute("aria-label", `Edit ${title.textContent}`);
    edit.disabled = state.busy || !state.menu;
    edit.addEventListener("click", () => {
        dishPicker.value = item.dishId;
        dishQuantity.value = item.quantity;
        dishQuantity.focus();
    });
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "button button-danger";
    remove.textContent = "Remove";
    remove.setAttribute("aria-label", `Remove ${title.textContent}`);
    remove.disabled = state.busy;
    remove.addEventListener("click", () => run(async () => {
        setGroup(await api(itemUrl(item.dishId), { method: "DELETE" }));
        if (dishPicker.value === item.dishId) itemForm.reset();
        setNotice("Dish removed from your items.");
    }));
    actions.append(edit, remove);
    line.append(actions);
    return line;
}

function renderGroup() {
    const group = state.group;
    const open = group.status === "OPEN";
    const host = isHost();
    const items = group.items ?? [];
    const own = items.filter(isOwnItem);
    const others = items.filter((item) => !isOwnItem(item));
    element("restaurant-name").textContent = state.menu?.restaurantName ?? group.restaurantName ?? group.restaurantId;
    element("group-status").textContent = open ? "Open for edits" : "Order placed";
    element("member-count").textContent = group.memberCount == null
        ? ""
        : `${group.memberCount} ${group.memberCount === 1 ? "member" : "members"}`;
    element("group-total").textContent = formattedMoney(group.total);
    element("group-eta").textContent = formattedEta(group.etaMinutes);
    element("empty-cart").hidden = items.length > 0;
    element("own-section").hidden = own.length === 0;
    element("member-section").hidden = others.length === 0;
    element("own-items").replaceChildren(...own.map((item) => lineElement(item, open)));
    element("member-items").replaceChildren(...others.map((item) => lineElement(item, false)));
    element("item-editor").hidden = !open;
    element("refresh-group").disabled = state.busy;
    element("save-item").disabled = state.busy || !state.menu || !state.menu.open;
    dishPicker.disabled = state.busy || !state.menu;
    dishQuantity.disabled = state.busy;
    element("host-checkout-only").hidden = !open || host;
    element("preview-group").hidden = !open || !host;
    element("preview-group").disabled = state.busy || items.length === 0;
    renderInvite(open, host);
    renderPreview(open, host);
    renderTracking(host);
}

function renderInvite(open, host) {
    const share = state.sharing;
    const visible = host && open;
    const shareable = visible && share?.groupId === state.group.groupId && Date.parse(share.expiresAt) > Date.now();
    element("invite-panel").hidden = !visible;
    element("invite-link-panel").hidden = !shareable;
    element("invite-link").value = shareable ? shareableUrl(share.token) : "";
    element("invite-expiry").textContent = shareable ? `Expires ${dateTime.format(new Date(share.expiresAt))}` : "";
    element("copy-invite").disabled = state.busy || !shareable;
    element("revoke-invite").disabled = state.busy;
}

function renderPreview(open, host) {
    const approval = state.preview;
    element("preview-panel").hidden = !open || !host || !approval;
    if (!approval) return;
    element("preview-items").replaceChildren(...approval.group.items.map((item) => lineElement(item, false)));
    element("preview-total").textContent = formattedMoney(approval.group.total);
    element("confirmation-expiry").textContent = `Confirm by ${dateTime.format(new Date(approval.expiresAt))}`;
    element("second-approval").hidden = !approval.requiresReconfirmation && !approval.isSecondApproval;
    element("second-approval").textContent = approval.isSecondApproval
        ? "Confirm again to place this order above ₹2,000."
        : "This order is above ₹2,000 and needs two approvals.";
    element("place-order").textContent = approval.isSecondApproval ? "Confirm again and place order" : "Confirm and place order";
    element("place-order").disabled = state.busy;
}

function renderTracking(host) {
    element("tracking-panel").hidden = !host || !state.order;
    if (!state.order) return;
    const statuses = {
        PLACED: "Placed", ACCEPTED: "Accepted", PREPARING: "Preparing", OUT_FOR_DELIVERY: "Out for delivery",
        DELIVERED: "Delivered", CANCELLED: "Cancelled",
    };
    element("order-status").textContent = statuses[state.order.status] ?? state.order.status;
    const remainingEta = state.order.delivery?.remainingEtaMinutes;
    const eta = element("order-eta");
    eta.hidden = remainingEta == null || remainingEta === 0;
    eta.textContent = eta.hidden ? "" : `${formattedEta(remainingEta)} remaining`;
    element("order-id").textContent = `Order ${state.order.orderId}`;
    element("refresh-order").disabled = state.busy;
}

function render() {
    const signedIn = !!state.token;
    const viewingGroup = signedIn && !!state.group && !state.creating && !state.pendingInvite;
    element("sign-in-panel").hidden = signedIn;
    element("sign-in-invite").hidden = !state.pendingInvite;
    signInForm.querySelector("button").disabled = state.busy;
    element("sign-out").hidden = !signedIn;
    element("sign-out").disabled = state.busy;
    element("join-panel").hidden = !signedIn || !state.pendingInvite;
    element("join-group").disabled = state.busy || !state.profile;
    element("create-panel").hidden = !signedIn || !state.creating || !!state.pendingInvite;
    element("create-group").disabled = state.busy || !state.restaurantsLoaded || restaurantPicker.options.length < 2;
    element("return-to-group").hidden = !state.group;
    element("return-to-group").disabled = state.busy;
    element("group-panel").hidden = !viewingGroup;
    element("new-group").hidden = !viewingGroup;
    element("new-group").disabled = state.busy;
    if (viewingGroup) renderGroup();
}

signInForm.addEventListener("submit", (event) => {
    event.preventDefault();
    const credentials = Object.fromEntries(new FormData(signInForm));
    run(async () => {
        const response = await api("/api/auth/login", { method: "POST", body: credentials, auth: false });
        state.token = response.token;
        sessionStorage.setItem(keys.token, state.token);
        state.sharing = readSession(keys.invite);
        signInForm.elements.password.value = "";
        await enterSignedIn();
    });
});

element("sign-out").addEventListener("click", () => {
    clearSignIn(true);
    render();
    setNotice("Signed out.");
    signInForm.elements.email.focus();
});

element("join-group").addEventListener("click", () => run(async () => {
    const group = await api(`${groupPath}/join`, { method: "POST", body: { inviteToken: state.pendingInvite } });
    await openGroup(group);
    setNotice("You joined the group order.");
}));

element("new-group").addEventListener("click", () => run(async () => {
    state.creating = true;
    await loadRestaurants();
}));

element("return-to-group").addEventListener("click", () => {
    state.creating = false;
    render();
});

createForm.addEventListener("submit", (event) => {
    event.preventDefault();
    const values = new FormData(createForm);
    const body = { restaurantId: values.get("restaurant") };
    if (values.get("budgetCap") !== "") body.budgetCap = Number(values.get("budgetCap"));
    if (values.get("maxEtaMinutes") !== "") body.maxEtaMinutes = Number(values.get("maxEtaMinutes"));
    run(async () => {
        const response = await api(groupPath, { method: "POST", body });
        state.sharing = { groupId: response.group.groupId, token: response.inviteToken, expiresAt: response.inviteExpiresAt };
        sessionStorage.setItem(keys.invite, JSON.stringify(state.sharing));
        await openGroup(response.group);
        createForm.reset();
        setNotice("Group created. Copy the invite link to share it.");
    });
});

element("refresh-group").addEventListener("click", () => run(async () => {
    await openGroup(await api(groupUrl()));
    setNotice("Shared cart refreshed.");
}));

dishPicker.addEventListener("change", () => {
    const existing = (state.group?.items ?? []).find((item) => isOwnItem(item) && item.dishId === dishPicker.value);
    dishQuantity.value = existing?.quantity ?? 1;
});

itemForm.addEventListener("submit", (event) => {
    event.preventDefault();
    const values = new FormData(itemForm);
    run(async () => {
        setGroup(await api(itemUrl(values.get("dishId")), { method: "PUT", body: { quantity: Number(values.get("quantity")) } }));
        itemForm.reset();
        setNotice("Dish saved to your items.");
    });
});

element("copy-invite").addEventListener("click", async () => {
    const link = element("invite-link");
    if (Date.parse(state.sharing.expiresAt) <= Date.now()) {
        render();
        setNotice("This invite link has expired.", true);
        return;
    }
    try {
        await navigator.clipboard.writeText(link.value);
        setNotice("Invite link copied.");
    } catch {
        link.focus();
        link.select();
        setNotice("Copy the selected invite link to share it.");
    }
});

element("revoke-invite").addEventListener("click", () => run(async () => {
    await api(groupUrl("/invite"), { method: "DELETE" });
    if (state.sharing?.groupId === state.group.groupId) {
        state.sharing = null;
        sessionStorage.removeItem(keys.invite);
    }
    setNotice("The invite link is revoked. Existing members can still open the cart.");
}));

element("preview-group").addEventListener("click", () => run(async () => {
    const approval = await api(groupUrl("/preview"), { method: "POST" });
    setGroup(approval.group);
    state.preview = approval;
    render();
    element("preview-title").focus();
}));

element("place-order").addEventListener("click", () => run(async () => {
    const approval = state.preview;
    if (Date.parse(approval.expiresAt) <= Date.now()) {
        state.preview = null;
        throw new Error("This preview has expired. Preview the cart again.");
    }
    try {
        state.order = await api("/api/orders", { method: "POST", body: { confirmationId: approval.confirmationId } });
    } catch (error) {
        if (error.response?.code === "RECONFIRM_REQUIRED") {
            state.preview = { ...approval, confirmationId: error.response.confirmationId, expiresAt: error.response.expiresAt, isSecondApproval: true };
            return;
        }
        if (error.status === 409 || error.status === 404) state.preview = null;
        throw error;
    }
    state.preview = null;
    state.group = { ...state.group, status: "ORDERED" };
    sessionStorage.setItem(keys.order, JSON.stringify({ groupId: state.group.groupId, orderId: state.order.orderId }));
    if (state.sharing?.groupId === state.group.groupId) {
        state.sharing = null;
        sessionStorage.removeItem(keys.invite);
    }
    setNotice("Group order placed.");
    render();
    element("tracking-title").focus();
}));

element("refresh-order").addEventListener("click", () => run(async () => {
    state.order = await api(`/api/orders/${encodeURIComponent(state.order.orderId)}`);
}));

const invite = new URLSearchParams(location.hash.slice(1)).get("invite");
if (invite && validInvite.test(invite)) state.pendingInvite = invite;
render();
if (state.token) run(enterSignedIn);
