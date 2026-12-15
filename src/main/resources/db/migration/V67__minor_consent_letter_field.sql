-- Plan 20261214-citizen-minor-journey, decision 15: a third upload page, the minor's consent letter
-- (minorsconsentletter_multiupload_1), filed under V47's "Minors Consent Letter (16-17 years)". V66's CHECK admits
-- exactly two field names, so a stage for the third would be refused at admission. Only the CHECK changes: the type
-- already exists (V47), and V66's shape CHECK and trigger do not name a field.
ALTER TABLE deedpoll_ownedstage DROP CONSTRAINT deedpoll_ownedstage_field_check;
ALTER TABLE deedpoll_ownedstage ADD CONSTRAINT deedpoll_ownedstage_field_check
    CHECK (field IN ('ajuploadsupporting_multiupload_1', 'consentlettertolodgeonbehalfofanadult_multiupload_1',
                     'minorsconsentletter_multiupload_1'));

-- Rolling back the application below this version: the old code never writes the third name, so the wider CHECK can
-- stay.
