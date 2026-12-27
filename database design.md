# Twiggy database design

User, Catalogue, and Ordering each own a Neon PostgreSQL database and their Flyway migrations. Local Compose and Vercel use the same schemas with environment-specific connections.

| Service | Database | Owns |
| --- | --- | --- |
| User | `twiggy_users` | Accounts, login credentials, personal MCP token digests, profiles, saved allergen exclusions, and chat summaries |
| Catalogue | `twiggy_catalogue` | Restaurants, dishes, availability, and the allergen dictionary |
| Ordering | `twiggy_ordering` | Personal and group carts, group invitations, checkout confirmations, order snapshots, and simulator state |

Foreign keys stay inside their owning database. Services exchange stable IDs and canonical codes through authenticated APIs. Ordering holds a user ID and catalogue IDs to associate records with their sources.

## Storage conventions

- Preserve catalogue IDs such as `R001` and `D0001` as strings. Use UUIDs for generated record identifiers.
- Store money as integer paise in `BIGINT` columns. Store the currency on orders. Twiggy v1 uses `INR`.
- Store event timestamps as UTC instants in `TIMESTAMP WITH TIME ZONE` columns. Store restaurant opening and closing times as local `TIME` values.
- Use `DECIMAL(9,6)` for coordinates. Check latitude and longitude bounds and require both coordinates if either is supplied. Store ratings in `DECIMAL(2,1)` and use `SMALLINT` for preparation time and spice.
- Store enumerated codes as bounded strings with check constraints. Add foreign keys, uniqueness, and positive-quantity checks in Flyway migrations, then let Hibernate validate the schema.

## User database

| Table | Columns and constraints |
| --- | --- |
| `users` | `id` primary key, `account_type` in `REGISTERED` or `EVAL`, `created_at`. |
| `user_credentials` | `user_id` primary key and foreign key to `users`, unique `email_normalized`, BCrypt `password_hash`. Registered users have a credentials row. Each eval token request creates its own user and profile. |
| `user_mcp_tokens` | `user_id` primary key and foreign key to `users`, unique `token_hash`, and `expires_at`. Each registered user can have one personal token. Account deletion cascades to the token row. |
| `user_profiles` | `user_id` primary key and foreign key to `users`, nullable `display_name`, `city`, nullable `address_text`, nullable `lat` and `lng`, `diet`, `default_budget_paise`, `version`, `updated_at`. Diet accepts `veg`, `jain`, `eggetarian`, and `nonveg`. |
| `profile_allergens` | `user_id` foreign key to `user_profiles`, `allergen_code`. The composite primary key prevents duplicate exclusions. |
| `user_chat_summaries` | `user_id` foreign key to `users`, `conversation_id` UUID, bounded `summary_text`, `preference_hints_json` stored as text, `revision`, `created_at`, and `updated_at`. The primary key is `(user_id, conversation_id)`. |

User Service creates each user, profile, exclusions, and any credentials in one transaction. Hibernate maintains the profile's optimistic-lock version. Chat profile previews use that version to detect edits made after the preview. Login and evaluator JWTs are issued from the user ID and have no session row.

Flyway V3 sets `ON DELETE CASCADE` on the credentials, profiles, and profile allergen foreign keys. V4 and V5 add chat summaries and personal MCP tokens with cascading foreign keys to `users`. V6 adds `display_name`. Account deletion removes all those user-owned rows in the same transaction. Ordering keeps its own snapshots and checks the current account before serving owned records.

```mermaid
erDiagram
    USERS ||--o| USER_CREDENTIALS : authenticates_with
    USERS ||--o| USER_MCP_TOKENS : connects_assistant_with
    USERS ||--|| USER_PROFILES : has
    USER_PROFILES ||--o{ PROFILE_ALLERGENS : excludes
    USERS ||--o{ USER_CHAT_SUMMARIES : remembers
```

User Service stores the SHA-256 digest of each random personal MCP token and returns the full token at generation. It locks the account row to serialize token replacement and revocation. An expired token is rejected and its row remains until rotation, explicit revocation, or account deletion.

### Chat summaries and preferences

`user_chat_summaries` has one row per user and conversation. Genie derives a compact summary from explicit food preference hints and saves it through Gateway. User derives `user_id` from the verified actor, validates the summary and preference fields, and updates the row only for a newer revision. Replaying an identical revision returns the existing summary. The recent-memory index uses `(user_id, updated_at DESC, conversation_id)`.

`summary_text` gives the user a readable overview of the saved hints. `preference_hints_json` holds a bounded list of structured food preferences with `kind`, `value`, and `source`. For example, `{"kind":"like","value":"mild food","source":"EXPLICIT"}` records a preference expressed by the user. The schema also accepts `INFERRED` as a source. Quantity changes, one-off meal requests, and full transcripts stay in the chat session.

Genie fetches recent summaries for the authenticated user and uses the preference hints alongside recent delivered personal orders. Recommendations check current diet, allergens, and budget from the profile. Ordering enforces current cart constraints when the user changes or checks out the cart. Clearing a conversation's memory removes that user's summary row and its preference hints.

### Time and weather ranking

Welcome suggestions use the existing User, Catalogue, and delivered Order data. Genie resolves meal time in India and uses coarse location for current weather. It ranks eligible dishes using saved preference hints, past orders, weather, and meal time. Current conditions are cached in Python for five minutes. The feature needs no additional database tables.

## Catalogue database

| Table | Columns and constraints |
| --- | --- |
| `restaurants` | Fixture `id` primary key, `name`, `city`, `cuisine`, optional `description`, `lat`, `lng`, `rating`, `opens_at`, `closes_at`, `is_open`, `price_band` from 1 to 4, `created_at`, and `updated_at`. |
| `dishes` | Fixture `id` primary key, `restaurant_id` foreign key to `restaurants`, `name`, `veg_type` in `veg`, `egg`, or `nonveg`, `jain_friendly`, `spice_level` from 0 to 5, `price_paise`, `prep_minutes`, `rating`. Check that a Jain-friendly dish is vegetarian. |
| `allergens` | Immutable `code` primary key. The same code identifies the allergen in API responses. |
| `dish_allergens` | `dish_id` foreign key to `dishes`, `allergen_code` foreign key to `allergens`. Both columns form the primary key. |

The importer populates the dictionary from the selected `dishes.json`. The organiser fixture yields `dairy`, `egg`, `gluten`, `peanut`, `shellfish`, `soy`, and `tree_nut`. `GET /api/signup/options` reads the seeded city names and allergen codes for Genie’s signup and preferences forms.

```mermaid
erDiagram
    RESTAURANTS ||--o{ DISHES : serves
    DISHES ||--o{ DISH_ALLERGENS : declares
    ALLERGENS ||--o{ DISH_ALLERGENS : classifies
```

User Service validates profile allergen code format. Ordering validates requested cart exclusions against the Catalogue dictionary. Ordering combines profile and cart exclusions and compares the codes against the dish’s allergen links independently of its diet classification.

The `dishes(restaurant_id)` index supports menu reads. Repeated dish names keep distinct fixture IDs. Catalogue retains source descriptions and returns structured dish data to MCP and Genie. Commerce uses `is_open` as the availability gate and exposes the stored opening and closing times for display.

Delivery estimates add minutes for straight-line travel between the restaurant and the delivery pin to the dish's preparation minutes. A cart uses the longest preparation time for any of its dishes. For an eval profile without coordinates in a supported city, User returns the mean restaurant coordinates for that city and leaves the saved profile unchanged. Registered users need a delivery pin at checkout and when applying a time limit to a nonempty cart. Editing the city or address without a replacement pair clears the old coordinates. [Evaluator coordinate handling](userService/src/main/java/com/twiggy/userService/service/UserProfileService.java)

## Ordering database

| Table | Columns and constraints |
| --- | --- |
| `carts` | `id` primary key, unique `user_id`, nullable `restaurant_id`, `revision`, nullable `budget_cap_paise` and `max_eta_minutes`, `updated_at`. Keep the cart header and advance its revision when clearing or editing it. |
| `cart_items` | `cart_id` foreign key to `carts`, `dish_id`, positive `quantity`. The primary key is `(cart_id, dish_id)`. |
| `cart_allergen_exclusions` | `cart_id` foreign key to `carts`, `allergen_code`. Both columns form the primary key. |
| `checkout_confirmations` | Opaque `id` primary key, one cart reference, `user_id`, `cart_revision`, `profile_revision`, `quoted_total_paise`, `quoted_eta_minutes`, `created_at`, `expires_at`, `stage`, `state`, optional `consumed_at`, and a unique optional `prior_confirmation_id` referencing the previous confirmation. Group quotes also save `member_profile_versions_json`. |
| `checkout_confirmation_items` | `confirmation_id` foreign key to `checkout_confirmations`, `dish_id`, optional `dish_name`, positive `quantity`, `unit_price_paise`. The primary key is `(confirmation_id, dish_id)`. |
| `orders` | `id` primary key, `user_id`, `restaurant_id`, `restaurant_name`, one cart reference, `cart_revision`, unique `confirmation_id` foreign key to `checkout_confirmations`, `total_paise`, `currency`, `delivery_city`, nullable `delivery_address_text`, `delivery_lat`, `delivery_lng`, `eta_minutes`, nullable `prep_minutes`, `placed_at`, nullable `cancelled_at`, optional `demo_delivery_stage` and `demo_delivered_at`. A unique `(cart_id, cart_revision)` constraint applies to personal orders. |
| `order_items` | `order_id` foreign key to `orders`, `dish_id`, `dish_name`, positive `quantity`, `unit_price_paise`. The primary key is `(order_id, dish_id)`. |

```mermaid
erDiagram
    CARTS ||--o{ CART_ITEMS : contains
    CARTS ||--o{ CART_ALLERGEN_EXCLUSIONS : excludes
    CARTS ||--o{ CHECKOUT_CONFIRMATIONS : previews
    CHECKOUT_CONFIRMATIONS ||--o{ CHECKOUT_CONFIRMATION_ITEMS : quotes
    CHECKOUT_CONFIRMATIONS ||--o| ORDERS : authorizes
    CARTS ||--o{ ORDERS : produces
    ORDERS ||--|{ ORDER_ITEMS : contains
```

Changing the delivery time limit advances the personal cart revision and makes its existing confirmations stale. `PATCH /api/cart` accepts `maxEtaMinutes` in whole minutes or `null` to remove the limit. An omitted field preserves the current limit. Removing dishes or emptying the cart preserves the cap. Placing an order clears the cart’s items and constraints. The budget and delivery caps are cart terms. The profile holds the default budget and delivery location.

Each preview binds the user, cart revision, profile version, quoted lines, and expiration. Confirmations use stages `INITIAL` and `SECOND_APPROVAL` and states `ACTIVE`, `SUPERSEDED`, and `CONSUMED`. The default preview lifetime is five minutes. Creating a preview or issuing the second approval keeps the cart revision.

At placement, Ordering reloads the profile and catalogue terms, then locks the cart and confirmation and checks the validated revisions and quote. An opt-in personal preview can exceed the saved default budget while still enforcing the explicit cart cap, diet, allergens, and ETA. Genie discloses the amount and asks for approval. A valid first submission above ₹2,000 supersedes the initial confirmation and issues a second confirmation that keeps the quote and original expiry. The final submission inserts the order and its immutable lines, consumes the confirmation, and clears the personal cart in one transaction. The unique confirmation and cart-revision constraints protect against duplicate placement.

The `orders(user_id, placed_at DESC)` index supports owner history. `checkout_confirmations(cart_id, cart_revision)` supports personal preview lookup. Order rows and lines preserve restaurant, address, dish, quantity, and price as of placement.

### Order progression and tracking

Ordering derives the simulator stage from `placed_at`, the saved longest preparation duration, and `eta_minutes`. Acceptance and preparation normally start after 5 and 15 seconds, with thresholds clamped to the kitchen duration. Dispatch uses the saved preparation duration. Older orders with `prep_minutes = NULL` use 60% of ETA for dispatch. Automatic delivery occurs at `placed_at + eta_minutes`. Cancellation stores `cancelled_at` and is available before dispatch.

When demo delivery controls are enabled, a registered owner can advance one stage after supplying the expected current stage. Ordering updates `demo_delivery_stage` under a row lock and saves `demo_delivered_at` when that step reaches delivery. Tracking displays the later of the automatic and demo stages, with cancellation taking precedence.

Genie streams the initial owned order and subsequent changes through `GET /genie/orders/{order_id}/events`. It checks Gateway every five seconds for updated snapshots while the stream is open. Tracking uses the saved order and simulator state.

### Group orders

Ordering migration `V3__create_group_orders.sql` creates the group tables and links them to checkout and orders. Migration `V6__create_group_chat_messages.sql` adds the transcript.

| Table | Columns and constraints |
| --- | --- |
| `group_carts` | `id` primary key, `host_user_id`, `restaurant_id`, `delivery_city`, `delivery_address_text`, `delivery_lat`, `delivery_lng`, nullable `budget_cap_paise` and `max_eta_minutes`, `revision`, `status` in `OPEN` or `ORDERED`, `created_at`, `updated_at`. |
| `group_cart_members` | `group_cart_id` foreign key to `group_carts`, `user_id`, `joined_at`. The primary key is `(group_cart_id, user_id)`. A member is the host when their ID matches `group_carts.host_user_id`. |
| `group_cart_invites` | `id` primary key, `group_cart_id` foreign key to `group_carts`, unique `token_digest`, `expires_at`, nullable `revoked_at`. |
| `group_cart_items` | `group_cart_id`, `member_user_id`, `dish_id`, positive `quantity`. The primary key is `(group_cart_id, member_user_id, dish_id)`. The first two columns reference the membership key. |
| `group_chat_messages` | Ordered `id`, `group_cart_id`, `kind`, `sender_id`, `sender_name`, `text`, and `created_at`. A Genie reply references a member message in the same group via unique `reply_to_id`. A targeted suggestion includes a member `recipient_id` and uses `suggested_dish_id` for one dish or `suggested_dish_ids` for an ordered list. Migration `V7__add_group_chat_dish_choices.sql` adds the list. |

```mermaid
erDiagram
    GROUP_CARTS ||--|{ GROUP_CART_MEMBERS : includes
    GROUP_CARTS ||--o{ GROUP_CART_INVITES : shares
    GROUP_CARTS ||--o{ GROUP_CHAT_MESSAGES : contains
    GROUP_CART_MEMBERS ||--o{ GROUP_CART_ITEMS : adds
    GROUP_CARTS ||--o{ CHECKOUT_CONFIRMATIONS : previews
    GROUP_CARTS ||--o| ORDERS : produces
```

Creating the group snapshots the host's delivery address and coordinates and sets a shared budget based on the host's saved budget and any requested cap. Ordering stores the invite's token digest. A signed-in user redeems a valid invite to join. Members can edit their own lines while the group is open. A new member or changed item advances the group revision under a row lock. Preview and placement require the host.

`checkout_confirmations` and `orders` have foreign keys to both cart tables and check that exactly one reference is supplied, `cart_id` or `group_cart_id`. The selected cart's revision is stored in `cart_revision`. Group confirmations store the host and current item contributors' profile revisions in `checkout_confirmations.member_profile_versions_json`. A partial index on `(group_cart_id, cart_revision)` covers group previews. A unique group cart ID on orders enforces one final order per group.

Ordering checks each contributor’s diet and allergen exclusions on their own lines and applies the host’s allergen exclusions across the cart. Preview and placement also enforce the restaurant’s availability, the lower of the shared cap and the host’s current budget, and the group delivery time limit. At placement, Ordering compares current member profile versions with the quote. Checkout combines quantities for shared dish IDs and the group’s item rows preserve member attribution.

Placement uses the same expiry, revision, and high-value reconfirmation checks as personal checkout. In one Ordering transaction, consume the confirmation, create the immutable host-owned order, set the group to `ORDERED`, and close its invites. Test stale previews after membership changes, checkout by a non-host, and concurrent placement.

## Database configuration and migrations

Provision separate service databases and roles. The hosting profile decides which environment variables supply the Neon JDBC URL, username, and password.

| Environment | Database variables |
| --- | --- |
| Local Spring and Compose | Each service reads `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` from its own environment. |
| Vercel | Project settings supply `TWIGGY_USER_DB_URL`, `TWIGGY_USER_DB_USERNAME`, and `TWIGGY_USER_DB_PASSWORD` for User, with the same suffixes on `TWIGGY_CATALOGUE_DB_*` and `TWIGGY_ORDERING_DB_*` for the other services. |

Use separate target data for Preview and Production, for example separate Neon branches. Flyway applies the packaged migrations on application startup, and Hibernate validates the schema. [Local setup](README.md#local-setup) · [Vercel database setup](deploy/vercel/GITHUB-DEPLOYMENT.md#3-prepare-the-hosted-neon-databases) · [Vercel environment template](deploy/vercel/.env.example)

Each service keeps an independent Flyway history. Its migration directory is the source of truth for tables and constraints. [User migrations](userService/src/main/resources/db/migration) · [Catalogue migrations](catalogueService/src/main/resources/db/migration) · [Ordering migrations](orderingService/src/main/resources/db/migration)

### Catalogue seed and acceptance checks

Flyway creates the Catalogue tables. The opt-in `seed` profile imports the default fixture or a same-format catalogue configured with `TWIGGY_DATA_DIR`. Seed each hosted Catalogue target from the personal PC using the same connection as that target. The normal Vercel runtime uses the `vercel` profile. The importer validates the dataset, inserts the distinct allergen codes before their dish links, and writes the batch in one transaction. Reimporting the same fixture keeps its counts stable. Use a fresh test database or branch for unrelated catalogues with reused IDs. [Catalogue import](README.md#catalogue-import)

- Verify that the supplied fixture produces **120 restaurants, 3,000 dishes, 25 dishes per restaurant, seven allergen codes, and 3,133 dish-allergen links**, with 430 dishes at zero spice and nine closed restaurants.
- Verify that menu `R001` retains both Rava Upma variants `D0003` and `D0004` with their respective prices and preparation times.
- Verify that two eval token requests produce separate profiles and that owned carts, confirmations, and orders stay isolated.
- Verify that concurrent placement against the same cart revision creates one order, consumes one confirmation, and leaves the next cart revision empty.
- Verify that replaying an identical chat-summary revision returns the existing row and that clearing a conversation deletes only the caller's summary.

See the [architecture](ARCHITECTURE.md), [low-level design](LLD.md), and [implementation plan](plan.md) for service responsibilities, API flows, and build sequence. The [dataset guide](data/twiggy_genie_v1/README.md) describes the supplied seed fields.
