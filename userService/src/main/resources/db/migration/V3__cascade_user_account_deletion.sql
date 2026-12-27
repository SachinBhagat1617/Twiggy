ALTER TABLE user_credentials
    DROP CONSTRAINT user_credentials_user_id_fkey,
    ADD CONSTRAINT user_credentials_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE;

ALTER TABLE user_profiles
    DROP CONSTRAINT user_profiles_user_id_fkey,
    ADD CONSTRAINT user_profiles_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE;

ALTER TABLE profile_allergens
    DROP CONSTRAINT profile_allergens_user_id_fkey,
    ADD CONSTRAINT profile_allergens_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES user_profiles (user_id) ON DELETE CASCADE;
