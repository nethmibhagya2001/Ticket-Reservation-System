(() => {
  const TOKEN_KEY = "tickethub.jwt";
  const state = {
    token: localStorage.getItem(TOKEN_KEY),
    user: null,
    editingEventId: null
  };

  const $ = (selector, root = document) => root.querySelector(selector);
  const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

  class ApiError extends Error {
    constructor(status, message) {
      super(message);
      this.status = status;
    }
  }

  function escapeHtml(value) {
    return String(value ?? "").replace(/[&<>"']/g, (character) => ({
      "&": "&amp;",
      "<": "&lt;",
      ">": "&gt;",
      '"': "&quot;",
      "'": "&#39;"
    })[character]);
  }

  function announce(message, kind = "info") {
    const notice = $("#notice");
    notice.textContent = message;
    notice.dataset.kind = kind;
    notice.hidden = false;
  }

  function errorMessage(error) {
    if (error instanceof ApiError) {
      if (error.status === 401) return error.message || "Your session has expired. Sign in again.";
      if (error.status === 403) return error.message || "You do not have permission to do that.";
      if (error.status === 409) return error.message || "That change conflicts with the current reservation or seat availability.";
    }
    return error.message || "The request could not be completed.";
  }

  async function api(path, options = {}) {
    const headers = new Headers(options.headers || {});
    headers.set("ngrok-skip-browser-warning", "true");
    if (state.token) headers.set("Authorization", `Bearer ${state.token}`);
    if (options.body && !headers.has("Content-Type")) {
      headers.set("Content-Type", "application/json");
    }

    const response = await fetch(path, { ...options, headers });
    const text = await response.text();
    let data = null;
    if (text) {
      try {
        data = JSON.parse(text);
      } catch {
        data = { message: text };
      }
    }

    if (!response.ok) {
      if (response.status === 401 && state.token) {
        clearSession();
      }
      const message = data?.message || data?.error || `Request failed (${response.status}).`;
      throw new ApiError(response.status, message);
    }
    return data;
  }

  function isRole(...roles) {
    return roles.includes(state.user?.role);
  }

  function clearSession() {
    state.token = null;
    state.user = null;
    localStorage.removeItem(TOKEN_KEY);
    updateSessionUi();
  }

  function setSession(authResponse) {
    state.token = authResponse.token;
    state.user = {
      username: authResponse.username,
      fullName: authResponse.fullName,
      role: authResponse.role
    };
    localStorage.setItem(TOKEN_KEY, state.token);
    updateSessionUi();
    $("#tokenDisplay").value = state.token;
    $("#tokenPayload").textContent = "Select “Decode token” to inspect the claims.";
    announce(`Signed in as ${state.user.fullName} (${state.user.role}).`, "success");
  }

  function updateSessionUi() {
    const signedIn = Boolean(state.token && state.user);
    $("#sessionLabel").textContent = signedIn
      ? `${state.user.fullName} · ${state.user.role}`
      : "Not signed in";
    $("#logoutButton").hidden = !signedIn;
    $("#authPanel").hidden = signedIn;
    $(".admin-tab").hidden = !isRole("ADMIN");
    $("#eventEditor").hidden = !isRole("ADMIN", "ORGANIZER");
    $("#tokenDisplay").value = state.token || "";

    if (!signedIn) {
      $("#eventsList").innerHTML = '<p class="empty-state">Sign in to load events.</p>';
      $("#reservationsList").innerHTML = '<p class="empty-state">Sign in to view reservations.</p>';
      $("#usersList").innerHTML = '<p class="empty-state">Admin access is required.</p>';
      $("#statsGrid").replaceChildren();
    }
  }

  function dateLabel(value) {
    if (!value) return "Date to be announced";
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
  }

  function renderEvent(event) {
    const total = Math.max(0, Number(event.totalSeats) || 0);
    const available = Math.max(0, Number(event.availableSeats) || 0);
    const soldPercent = total ? Math.min(100, Math.max(0, ((total - available) / total) * 100)) : 0;
    const canBook = isRole("CUSTOMER");
    const canManage = isRole("ADMIN", "ORGANIZER");
    const canDelete = isRole("ADMIN");
    return `
      <article class="event-card" data-event-id="${escapeHtml(event.id)}">
        <div>
          <p class="eyebrow">${escapeHtml(event.venue)}</p>
          <h3>${escapeHtml(event.name)}</h3>
          <p>${escapeHtml(event.description || "Join us for this live event.")}</p>
        </div>
        <div class="event-meta">
          <span>${escapeHtml(dateLabel(event.eventDate))}</span>
          <span>Organizer: ${escapeHtml(event.organizerUsername || "TicketHub")}</span>
          <span>Ticket price: ${Number(event.ticketPrice).toFixed(2)}</span>
        </div>
        <div class="seat-meter" aria-label="${available} of ${total} seats available">
          <div class="seat-meter-label">
            <span>${available} seats available</span>
            <span>${total} total</span>
          </div>
          <div class="meter-track" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${soldPercent.toFixed(0)}">
            <div class="meter-fill" style="width:${soldPercent}%"></div>
          </div>
        </div>
        ${canBook ? `
          <div class="book-row">
            <label class="sr-only" for="seats-${escapeHtml(event.id)}">Seats to reserve</label>
            <input id="seats-${escapeHtml(event.id)}" data-book-seats type="number" min="1" max="10" value="1" ${available < 1 ? "disabled" : ""}>
            <button class="button button-primary" type="button" data-book-event ${available < 1 ? "disabled" : ""}>Reserve seats</button>
          </div>` : ""}
        ${canManage ? `
          <div class="card-actions">
            <button class="button button-secondary" type="button" data-edit-event>Edit event</button>
            ${canDelete ? '<button class="button button-danger" type="button" data-delete-event>Delete event</button>' : ""}
          </div>` : ""}
      </article>`;
  }

  async function loadEvents(keyword = $("#eventKeyword").value.trim()) {
    if (!state.token) return;
    const query = keyword ? `?${new URLSearchParams({ keyword })}` : "";
    const events = await api(`/api/events${query}`);
    $("#eventsList").innerHTML = events.length
      ? events.map(renderEvent).join("")
      : '<p class="empty-state">No events match your search.</p>';
  }

  function reservationControls(reservation) {
    if (reservation.status !== "CONFIRMED" || !isRole("CUSTOMER", "ADMIN")) return "";
    return `
      <form class="reservation-controls" data-reservation-update="${escapeHtml(reservation.id)}">
        <label>Seats
          <input name="seats" type="number" min="1" max="10" value="${Number(reservation.seats)}" required>
        </label>
        <button class="button button-secondary" type="submit">Update seats</button>
        <button class="button button-danger" type="button" data-cancel-reservation="${escapeHtml(reservation.id)}">Cancel</button>
      </form>`;
  }

  function renderReservation(reservation) {
    const statusClass = reservation.status === "CONFIRMED" ? "confirmed" : "cancelled";
    return `
      <article class="reservation-card">
        <div>
          <h3>${escapeHtml(reservation.eventName)}</h3>
          <p>Code: ${escapeHtml(reservation.reservationCode)}</p>
          <p>${Number(reservation.seats)} seats · Total: ${Number(reservation.totalAmount).toFixed(2)}</p>
          ${isRole("ADMIN", "ORGANIZER") ? `<p>Customer: ${escapeHtml(reservation.customerUsername)}</p>` : ""}
          <span class="status-pill ${statusClass}">${escapeHtml(reservation.status)}</span>
        </div>
        ${reservationControls(reservation)}
      </article>`;
  }

  async function loadReservations() {
    if (!state.token) return;
    const endpoint = isRole("CUSTOMER") ? "/api/reservations/my" : "/api/reservations";
    const reservations = await api(endpoint);
    $("#reservationsList").innerHTML = reservations.length
      ? reservations.map(renderReservation).join("")
      : '<p class="empty-state">No reservations found.</p>';
  }

  function renderStats(stats) {
    const values = [
      ["Total users", stats.totalUsers],
      ["Total events", stats.totalEvents],
      ["Tickets sold", stats.totalTicketsSold],
      ["Revenue", Number(stats.totalRevenue).toFixed(2)]
    ];
    $("#statsGrid").innerHTML = values.map(([label, value]) => `
      <article class="stat-card">
        <span>${escapeHtml(label)}</span>
        <strong>${escapeHtml(value)}</strong>
      </article>`).join("");
  }

  function renderUser(user) {
    const roles = ["CUSTOMER", "ORGANIZER", "ADMIN"];
    return `
      <article class="user-card">
        <div>
          <h3>${escapeHtml(user.fullName)}</h3>
          <p>@${escapeHtml(user.username)} · ${escapeHtml(user.role)}</p>
        </div>
        <form class="user-edit-form" data-user-edit="${escapeHtml(user.id)}">
          <label>Full name
            <input name="fullName" value="${escapeHtml(user.fullName)}" required>
          </label>
          <label>Role
            <select name="role">
              ${roles.map((role) => `<option value="${role}" ${role === user.role ? "selected" : ""}>${role}</option>`).join("")}
            </select>
          </label>
          <label>New password <span class="form-hint inline-hint">(leave blank to keep current)</span>
            <input name="password" type="password" minlength="6" autocomplete="new-password">
          </label>
          <div class="card-actions">
            <button class="button button-secondary" type="submit">Save user</button>
            <button class="button button-danger" type="button" data-delete-user="${escapeHtml(user.id)}">Delete user</button>
          </div>
        </form>
      </article>`;
  }

  async function loadAdmin() {
    if (!isRole("ADMIN")) return;
    const [stats, users] = await Promise.all([
      api("/api/admin/stats"),
      api("/api/admin/users")
    ]);
    renderStats(stats);
    $("#usersList").innerHTML = users.length
      ? users.map(renderUser).join("")
      : '<p class="empty-state">There are no users to display.</p>';
  }

  async function refreshWorkspace() {
    if (!state.token) return;
    try {
      await Promise.all([loadEvents(), loadReservations()]);
      if (isRole("ADMIN")) await loadAdmin();
    } catch (error) {
      announce(errorMessage(error), error instanceof ApiError && error.status === 403 ? "warning" : "error");
    }
  }

  function startEventEdit(event) {
    state.editingEventId = event.id;
    const form = $("#eventForm");
    form.elements.name.value = event.name;
    form.elements.venue.value = event.venue;
    form.elements.eventDate.value = String(event.eventDate || "").slice(0, 16);
    form.elements.totalSeats.value = event.totalSeats;
    form.elements.ticketPrice.value = event.ticketPrice;
    form.elements.description.value = event.description || "";
    $("#eventEditorTitle").textContent = "Edit event";
    $("#cancelEventEdit").hidden = false;
    $("#eventEditor").scrollIntoView({ behavior: "smooth", block: "center" });
  }

  function stopEventEdit() {
    state.editingEventId = null;
    $("#eventForm").reset();
    $("#eventEditorTitle").textContent = "Create an event";
    $("#cancelEventEdit").hidden = true;
  }

  function activateTab(name) {
    $$(".tab-button").forEach((button) => {
      button.classList.toggle("is-active", button.dataset.tab === name);
    });
    $$("[data-panel]").forEach((panel) => {
      const active = panel.dataset.panel === name;
      panel.classList.toggle("is-active", active);
      panel.hidden = !active;
    });
    if (name === "reservations") loadReservations().catch((error) => announce(errorMessage(error), "error"));
    if (name === "admin") loadAdmin().catch((error) => announce(errorMessage(error), "error"));
  }

  $("#loginForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    try {
      const response = await api("/api/auth/login", {
        method: "POST",
        body: JSON.stringify({
          username: form.get("username"),
          password: form.get("password")
        })
      });
      setSession(response);
      await refreshWorkspace();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#registerForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    try {
      const response = await api("/api/auth/register", {
        method: "POST",
        body: JSON.stringify({
          fullName: form.get("fullName"),
          username: form.get("username"),
          password: form.get("password"),
          role: form.get("role")
        })
      });
      setSession(response);
      event.currentTarget.reset();
      await refreshWorkspace();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $$(".demo-button").forEach((button) => {
    button.addEventListener("click", () => {
      $("#loginForm").elements.username.value = button.dataset.demoUser;
      $("#loginForm").elements.password.focus();
      announce(`Enter the configured password for the ${button.dataset.demoUser} demo account.`);
    });
  });

  $("#logoutButton").addEventListener("click", () => {
    clearSession();
    stopEventEdit();
    announce("You have signed out.", "success");
  });

  $$(".tab-button").forEach((button) => {
    button.addEventListener("click", () => activateTab(button.dataset.tab));
  });

  $("#eventSearchForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    try {
      await loadEvents($("#eventKeyword").value.trim());
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#eventForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const payload = {
      name: form.get("name"),
      description: form.get("description"),
      venue: form.get("venue"),
      eventDate: form.get("eventDate"),
      totalSeats: Number(form.get("totalSeats")),
      ticketPrice: Number(form.get("ticketPrice"))
    };
    try {
      const editingId = state.editingEventId;
      await api(editingId ? `/api/events/${encodeURIComponent(editingId)}` : "/api/events", {
        method: editingId ? "PUT" : "POST",
        body: JSON.stringify(payload)
      });
      stopEventEdit();
      announce(editingId ? "Event updated." : "Event created.", "success");
      await loadEvents();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#cancelEventEdit").addEventListener("click", stopEventEdit);

  $("#eventsList").addEventListener("click", async (event) => {
    const card = event.target.closest("[data-event-id]");
    if (!card) return;
    const eventId = card.dataset.eventId;
    try {
      if (event.target.closest("[data-book-event]")) {
        const seats = Number($("[data-book-seats]", card).value);
        await api("/api/reservations", {
          method: "POST",
          body: JSON.stringify({ eventId, seats })
        });
        announce(`Reservation created for ${seats} seat${seats === 1 ? "" : "s"}.`, "success");
        await Promise.all([loadEvents(), loadReservations()]);
      } else if (event.target.closest("[data-edit-event]")) {
        const events = await api("/api/events");
        const selected = events.find((item) => item.id === eventId);
        if (selected) startEventEdit(selected);
      } else if (event.target.closest("[data-delete-event]")) {
        if (!window.confirm("Delete this event? Events with confirmed reservations cannot be deleted.")) return;
        await api(`/api/events/${encodeURIComponent(eventId)}`, { method: "DELETE" });
        announce("Event deleted.", "success");
        await loadEvents();
      }
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#reservationsList").addEventListener("submit", async (event) => {
    const form = event.target.closest("[data-reservation-update]");
    if (!form) return;
    event.preventDefault();
    const seats = Number(new FormData(form).get("seats"));
    try {
      await api(`/api/reservations/${encodeURIComponent(form.dataset.reservationUpdate)}`, {
        method: "PUT",
        body: JSON.stringify({ seats })
      });
      announce("Reservation seat count updated.", "success");
      await Promise.all([loadEvents(), loadReservations()]);
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#reservationsList").addEventListener("click", async (event) => {
    const button = event.target.closest("[data-cancel-reservation]");
    if (!button) return;
    if (!window.confirm("Cancel this reservation and release its seats?")) return;
    try {
      await api(`/api/reservations/${encodeURIComponent(button.dataset.cancelReservation)}`, {
        method: "DELETE"
      });
      announce("Reservation cancelled; seats have been released.", "success");
      await Promise.all([loadEvents(), loadReservations()]);
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#usersList").addEventListener("submit", async (event) => {
    const form = event.target.closest("[data-user-edit]");
    if (!form) return;
    event.preventDefault();
    const values = new FormData(form);
    const payload = {
      fullName: values.get("fullName"),
      role: values.get("role")
    };
    const password = values.get("password");
    if (password) payload.password = password;
    try {
      await api(`/api/admin/users/${encodeURIComponent(form.dataset.userEdit)}`, {
        method: "PUT",
        body: JSON.stringify(payload)
      });
      announce("User updated.", "success");
      await loadAdmin();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#usersList").addEventListener("click", async (event) => {
    const button = event.target.closest("[data-delete-user]");
    if (!button) return;
    if (!window.confirm("Delete this user? Your own account and users with confirmed reservations cannot be deleted.")) return;
    try {
      await api(`/api/admin/users/${encodeURIComponent(button.dataset.deleteUser)}`, {
        method: "DELETE"
      });
      announce("User deleted.", "success");
      await loadAdmin();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  });

  $("#refreshReservations").addEventListener("click", () => {
    loadReservations().then(() => announce("Reservations refreshed.", "success"))
      .catch((error) => announce(errorMessage(error), "error"));
  });

  $("#refreshAdmin").addEventListener("click", () => {
    loadAdmin().then(() => announce("Admin data refreshed.", "success"))
      .catch((error) => announce(errorMessage(error), "error"));
  });

  $("#inspectToken").addEventListener("click", () => {
    try {
      if (!state.token) throw new Error("Sign in to inspect a token.");
      const segment = state.token.split(".")[1];
      if (!segment) throw new Error("The access token is not a valid JWT.");
      const normalized = segment.replace(/-/g, "+").replace(/_/g, "/");
      const padded = normalized.padEnd(Math.ceil(normalized.length / 4) * 4, "=");
      const bytes = Uint8Array.from(atob(padded), (character) => character.charCodeAt(0));
      $("#tokenPayload").textContent = JSON.stringify(JSON.parse(new TextDecoder().decode(bytes)), null, 2);
    } catch (error) {
      $("#tokenPayload").textContent = error.message;
    }
  });

  $("#checkIdentity").addEventListener("click", async () => {
    try {
      const identity = await api("/api/auth/me");
      $("#identityOutput").textContent = JSON.stringify(identity, null, 2);
    } catch (error) {
      $("#identityOutput").textContent = errorMessage(error);
      announce(errorMessage(error), "error");
    }
  });

  $("#copyToken").addEventListener("click", async () => {
    if (!state.token) {
      announce("Sign in before copying a token.", "warning");
      return;
    }
    try {
      await navigator.clipboard.writeText(state.token);
      announce("JWT copied to clipboard.", "success");
    } catch {
      announce("Clipboard access is unavailable in this browser.", "warning");
    }
  });

  async function initialize() {
    updateSessionUi();
    if (!state.token) return;
    try {
      const identity = await api("/api/auth/me");
      state.user = identity;
      updateSessionUi();
      await refreshWorkspace();
    } catch (error) {
      announce(errorMessage(error), "error");
    }
  }

  initialize();
})();
