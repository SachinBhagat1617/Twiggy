# Twiggy database design

Each Spring Boot service owns a Neon PostgreSQL database, its Flyway migrations, and the credentials that access it. Use Neon for local development and deployment.

| Service | Database | Owns |
| --- | --- | --- |
| User | `twiggy_users` | Accounts, login credentials, profiles, saved allergen exclusions, and chat summaries |
| Catalogue | `twiggy_catalogue` | Restaurants, dishes, availability, and the allergen dictionary |
| Ordering | `twiggy_ordering` | Carts, checkout confirmations, order snapshots, and cancellation state |
| Payment | `twiggy_payments` | Payment records, attempts, and provider references |

Foreign keys stay inside their owning database. Services exchange stable IDs and canonical codes through authenticated APIs. Ordering holds a user ID and catalogue IDs to associate records with their sources. Payment reads the committed order ID, user ID, amount, and currency from Ordering.

## Storage conventions

- Preserve catalogue IDs such as `R001` and `D0001` as strings. Use UUIDs for generated record identifiers.
- Store money as integer paise in `BIGINT` columns. Store the currency on orders and payments. Twiggy v1 uses `INR`.
- Store event timestamps as UTC instants in `TIMESTAMP WITH TIME ZONE` columns. Store restaurant opening and closing times as local `TIME` values.
- Use `DECIMAL(9,6)` for coordinates. Check latitude and longitude bounds and require both coordinates if either is supplied. Store ratings in `DECIMAL(2,1)` and use `SMALLINT` for preparation time and spice.
- Store enumerated codes as bounded strings with check constraints. Add foreign keys, uniqueness, and positive-quantity checks in Flyway migrations, then let Hibernate validate the schema.

## User database

| Table | Columns and constraints |
| --- | --- |
| `users` | `id` primary key, `account_type` in `REGISTERED` or `EVAL`, `created_at`. |
| `user_credentials` | `user_id` primary key and foreign key to `users`, unique `email_normalized`, `password_hash`. Registered users have a credentials row. Each eval token request creates its own user and profile. |
| `user_profiles` | `user_id` primary key and foreign key to `users`, `city`, nullable `address_text`, nullable `lat` and `lng`, `diet`, `default_budget_paise`, `version`, `updated_at`. Diet accepts `veg`, `jain`, `eggetarian`, and `nonveg`. |
| `profile_allergens` | `user_id` foreign key to `user_profiles`, `allergen_code`. The composite primary key prevents duplicate exclusions. |
| `user_chat_summaries` | `user_id` foreign key to `users`, `conversation_id` UUID, bounded `summary_text`, `preference_hints_json` stored as text, `revision`, `created_at`, and `updated_at`. The primary key is `(user_id, conversation_id)`. |

Create the user, profile, exclusions, and any credentials in one transaction. Increment the profile version when the address, coordinates, diet, budget, or exclusions change. Store the password hash in the credentials row and pass the authenticated user ID to downstream services.

Flyway V3 sets `ON DELETE CASCADE` on the existing credentials, profiles, and profile allergen foreign keys. Flyway V4 adds the chat summaries table with a cascading foreign key to `users`. Deleting an account removes its credentials, profile, exclusions, and conversation summaries in the same transaction.

```mermaid
erDiagram
    USERS ||--o| USER_CREDENTIALS : authenticates_with
    USERS ||--|| USER_PROFILES : has
    USER_PROFILES ||--o{ PROFILE_ALLERGENS : excludes
    USERS ||--o{ USER_CHAT_SUMMARIES : remembers
```

### Chat summaries and preferences

Use `user_chat_summaries` as the common table for all users, with one row per user and conversation. Genie generates the summary and saves it through the User service API. User derives `user_id` from the verified actor, validates the summary and preference fields, and updates the row only for a newer revision. Replaying an identical revision returns the existing summary. Index `(user_id, updated_at)` for recent-memory reads.

`summary_text` captures context for resuming that conversation. `preference_hints_json` holds a bounded list of structured food preferences with `kind`, `value`, and `source`. For example, `{"kind":"spice","value":"mild","source":"EXPLICIT"}` records that the user asked to remember a mild-food preference. Inferred hints use `INFERRED` so Genie can give explicit preferences priority. Quantity changes and one-off meal requests remain conversation context.

Genie fetches recent summaries for the authenticated user and uses the preference hints alongside completed order history. Treat summary text as user context. Diet, allergens, and budget come from the current profile, and cart state comes from Ordering. Clearing a conversation's memory removes that user's summary row and its preference hints.

### Optional time and weather ranking

Use the user's current delivery city and local time in `Asia/Kolkata` to compute the daypart and obtain weather conditions at request time. Rank eligible dishes using those inputs and the user's existing preference hints. Apply diet, allergens, budget, availability, and ETA before ranking. If weather is unavailable, use the daypart and saved preferences. Reuse the User and Catalogue tables for this feature.

## Catalogue database

| Table | Columns and constraints |
| --- | --- |
| `restaurants` | Fixture `id` primary key, `name`, `city`, `cuisine`, `description`, `lat`, `lng`, `rating`, `opens_at`, `closes_at`, `is_open`, `price_band`. |
| `dishes` | Fixture `id` primary key, `restaurant_id` foreign key to `restaurants`, `name`, `veg_type` in `veg`, `egg`, or `nonveg`, `jain_friendly`, `spice_level` from 0 to 5, `price_paise`, `prep_minutes`, `rating`. Check that a Jain-friendly dish is vegetarian. |
| `allergens` | Immutable `code` primary key. The same code identifies the allergen in API responses. |
| `dish_allergens` | `dish_id` foreign key to `dishes`, `allergen_code` foreign key to `allergens`. Both columns form the primary key. |

The importer populates the dictionary from the selected `dishes.json`. The original fixture yields seven codes `dairy`, `egg`, `gluten`, `peanut`, `shellfish`, `soy`, and `tree_nut`. The planned `GET /api/allergens` endpoint returns `{code}` entries.

```mermaid
erDiagram
    RESTAURANTS ||--o{ DISHES : serves
    DISHES ||--o{ DISH_ALLERGENS : declares
    ALLERGENS ||--o{ DISH_ALLERGENS : classifies
```

Validate allergen codes when a profile or cart exclusion is written. Store the exact canonical code in User and Ordering. Apply profile and cart exclusions as a union and compare the codes against `dish_allergens` independently of diet.

Index `restaurants(city, cuisine)` and `dishes(restaurant_id)` for search and menu reads. Preserve repeated dish names as distinct fixture IDs. Expose structured catalogue data to MCP and Genie and retain descriptive prose within Catalogue. Treat `is_open = false` as a hard availability gate. A closing time earlier than the opening time belongs to the next day.

Use restaurant and delivery coordinates for travel estimates and add dish preparation time. For a cart, add the longest preparation time to the travel estimate. Use documented city coordinates for city-only eval profiles. An ordinary profile needs delivery coordinates at checkout and when verifying a requested ETA cap. Clear stale coordinates when an address changes without a replacement pair.

## Ordering database

| Table | Columns and constraints |
| --- | --- |
| `carts` | `id` primary key, unique `user_id`, nullable `restaurant_id`, `revision`, nullable `budget_cap_paise` and `max_eta_minutes`, `updated_at`. Keep the cart header and advance its revision when clearing or editing it. |
| `cart_items` | `cart_id` foreign key to `carts`, `dish_id`, positive `quantity`. The primary key is `(cart_id, dish_id)`. |
| `cart_allergen_exclusions` | `cart_id` foreign key to `carts`, `allergen_code`. Both columns form the primary key. |
| `checkout_confirmations` | Opaque `id` primary key, `cart_id` foreign key to `carts`, `user_id`, `cart_revision`, `profile_revision`, `quoted_total_paise`, `quoted_eta_minutes`, `created_at`, `expires_at`, `stage`, `state`, nullable `consumed_at`, and nullable `prior_confirmation_id` referencing the previous confirmation. Make the prior confirmation reference unique when populated. |
| `checkout_confirmation_items` | `confirmation_id` foreign key to `checkout_confirmations`, `dish_id`, positive `quantity`, `unit_price_paise`. The primary key is `(confirmation_id, dish_id)`. |
| `orders` | `id` primary key, `user_id`, `restaurant_id`, `restaurant_name`, `cart_id` foreign key to `carts`, `cart_revision`, unique `confirmation_id` foreign key to `checkout_confirmations`, `total_paise`, `currency`, `delivery_city`, nullable `delivery_address_text`, `delivery_lat`, `delivery_lng`, `eta_minutes`, `placed_at`, nullable `cancelled_at`. Enforce uniqueness on `(cart_id, cart_revision)`. |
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

Bind each preview to the user, cart revision, profile version, quoted lines, and expiration. Use stages `INITIAL` and `SECOND_APPROVAL` and states `ACTIVE`, `SUPERSEDED`, and `CONSUMED`. Determine expiry from `expires_at`. A preview event and any high-value stage change leave the cart revision intact.

For placement, read the current profile and catalogue terms from their owners, then lock the cart and confirmation and verify that the validated cart revision still matches. Require a new preview if a relevant profile or quote changes. A valid first submission strictly above ₹2,000 supersedes the initial confirmation and issues a second-approval confirmation for the same quote. A valid final submission inserts the order and immutable lines, consumes the confirmation, and clears the cart in one transaction. The unique confirmation and cart-revision constraints protect against duplicate placement even when several requests race.

Index `orders(user_id, placed_at)` for owner history and `checkout_confirmations(cart_id, cart_revision)` for preview lookup. Preserve restaurant, address, dish, quantity, and price snapshots after placement. Derive simulator stages from `placed_at` and the configured thresholds. Use `cancelled_at` to persist a cancellation.

### Optional group orders

Add group tables in a later Ordering migration. Personal cart tables keep their existing structure.

| Table | Columns and constraints |
| --- | --- |
| `group_carts` | `id` primary key, `host_user_id`, `restaurant_id`, `delivery_city`, `delivery_address_text`, `delivery_lat`, `delivery_lng`, nullable `budget_cap_paise` and `max_eta_minutes`, `revision`, `status` in `OPEN` or `ORDERED`, `created_at`, `updated_at`. |
| `group_cart_members` | `group_cart_id` foreign key to `group_carts`, `user_id`, `role` in `HOST` or `MEMBER`, `joined_at`. The primary key is `(group_cart_id, user_id)`. Create the host membership with the cart. |
| `group_cart_invites` | `id` primary key, `group_cart_id` foreign key to `group_carts`, unique `token_digest`, `expires_at`, nullable `revoked_at`. |
| `group_cart_items` | `group_cart_id`, `member_user_id`, `dish_id`, positive `quantity`. The primary key is `(group_cart_id, member_user_id, dish_id)`. The first two columns reference the membership key. |

```mermaid
erDiagram
    GROUP_CARTS ||--|{ GROUP_CART_MEMBERS : includes
    GROUP_CARTS ||--o{ GROUP_CART_INVITES : shares
    GROUP_CART_MEMBERS ||--o{ GROUP_CART_ITEMS : adds
```

Redeem a valid, unexpired invite under a signed-in user and store only the opaque token's digest. The invite grants membership access. The host's authenticated identity is required for preview and placement. Members can edit their own lines while the cart is open. Lock the group cart and increment its revision when its checkout terms, item quantities, or membership change.

Extend `checkout_confirmations` and `orders` with a nullable local FK `group_cart_id`. In that migration, allow `cart_id` to be nullable and require exactly one cart reference on each row. Reuse `cart_revision` for the selected source. For group previews, store an object mapping each contributor's user ID to their profile version in `checkout_confirmations.member_profile_versions_json`, a nullable text column. Keep personal order uniqueness and require a unique group cart ID on orders, so each group has one final order.

On member edits, preview, and placement, apply each contributor's current diet and allergen exclusions to their own lines. Apply the host's diet and allergens, the restaurant's availability, and the shared budget and ETA caps to the whole cart. At placement, compare current contributor profile versions with the quote. Quote combined quantities for shared dish IDs and retain the member attribution on the group lines.

Placement uses the same expiry, revision, and high-value reconfirmation checks as personal checkout. In one Ordering transaction, consume the confirmation, create the immutable host-owned order, set the group to `ORDERED`, and close its invites. Test stale previews after membership changes, checkout by a non-host, and concurrent placement.

## Payment database

| Table | Columns and constraints |
| --- | --- |
| `payments` | `id` primary key, unique `order_id`, `user_id`, `amount_paise`, `currency`, `provider`, `status` in `PENDING`, `PAID`, or `FAILED`, unique `provider_create_key`, nullable `provider_order_ref`, `created_at`, `updated_at`, nullable `paid_at`. Enforce uniqueness on `(provider, provider_order_ref)` when the reference is present. |
| `payment_attempts` | `id` primary key, `payment_id` foreign key to `payments`, unique `request_key`, nullable unique `provider_payment_ref`, `status` in `PENDING`, `SUCCEEDED`, or `FAILED`, `created_at`, nullable `completed_at`. |

```mermaid
erDiagram
    PAYMENTS ||--o{ PAYMENT_ATTEMPTS : records
```

Create or load one logical payment using the placed order ID. Keep the amount and currency from the committed order. Persist the provider creation key before requesting the first provider order. Reconcile an uncertain creation result before making another create request. Repeated attempt keys return the existing attempt. A failed attempt can be retried with a fresh attempt key. Lock the payment row when applying a verified result or returning an existing paid result.

Use a mock provider in local development. Use Razorpay Test Mode after committing the order when payment integration is enabled. Store only amount and currency, internal state, timestamps, and opaque provider references. Load credentials from the environment and keep card entry in provider checkout. Order delivery status and payment status are independent. If webhook support is added later, deduplicate verified events by provider event ID before applying them.

## Migration and seed checks

Provision the service databases with scoped roles. Start with an empty Neon database for Catalogue. Set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` for each app. Catalogue uses the direct Neon JDBC connection for runtime queries and Flyway. [Local setup](README.md#local-setup)

Each service keeps an independent Flyway history. Catalogue reads `classpath:db/migration`, beginning with `V1__create_restaurants.sql`. Run repository and checkout tests on PostgreSQL before using Neon in the demo.

Flyway creates the Catalogue tables. The opt-in `seed` profile imports the default fixture or a same-format catalogue configured with `TWIGGY_DATA_DIR`. Validate IDs, parent references, classifications, and allergen codes before writing rows. Insert the distinct codes exactly as supplied in `dishes.json` before writing dish-allergen links in the same import transaction. Key the import by supplied IDs so importing the same dataset twice leaves the counts stable. Load other seed catalogues into their own development database.

- Verify that the supplied fixture produces **120 restaurants, 3,000 dishes, 25 dishes per restaurant, seven allergen codes, and 3,133 dish-allergen links**, with 430 dishes at zero spice and nine closed restaurants.
- Verify that menu `R001` retains both Rava Upma variants `D0003` and `D0004` with their respective prices and preparation times.
- Verify that two eval token requests produce separate profiles and that owned carts, confirmations, orders, and payments stay isolated.
- Verify that concurrent placement against the same cart revision creates one order, consumes one confirmation, and leaves the next cart revision empty.
- Verify that replaying a payment request key returns the existing attempt and that the order still has one logical payment.

See the [architecture](ARCHITECTURE.md), [low-level design](LLD.md), and [implementation plan](plan.md) for service responsibilities, API flows, and build sequence. The [dataset guide](data/twiggy_genie_v1/README.md) describes the supplied seed fields.
