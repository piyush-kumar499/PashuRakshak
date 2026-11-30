package com.pashurakshak.app.data.local

object Migrations {

    data class Migration(
        val version: Int,
        val sql: String,
    )

    val all: List<Migration> = listOf(
        Migration(version = 1, sql = INITIAL_SCHEMA),
        Migration(version = 2, sql = FARMERS_TABLE),
        Migration(version = 3, sql = ADD_VET_ASSESSMENT_COLUMNS),
        Migration(version = 4, sql = ADD_QR_AND_DISEASE_COLUMNS),
        Migration(version = 5, sql = ADD_QR_VERIFIED_COLUMNS),
        Migration(version = 6, sql = ADD_RESOLUTION_COLUMNS),
        Migration(version = 7, sql = PENDING_SYNC_QUEUE),
        Migration(version = 8, sql = SYNC_STATE),
    )

    private const val SYNC_STATE = """
        CREATE TABLE IF NOT EXISTS sync_state (
            key TEXT PRIMARY KEY NOT NULL,
            value TEXT NOT NULL
        );
    """

    private const val PENDING_SYNC_QUEUE = """
        CREATE TABLE IF NOT EXISTS pending_sync (
            entity_type TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            operation TEXT NOT NULL CHECK (operation IN ('upsert', 'delete')),
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (entity_type, entity_id)
        );
        INSERT OR IGNORE INTO pending_sync (entity_type, entity_id, operation, updated_at)
            SELECT 'animal', id, 'upsert', CAST(strftime('%s', 'now') AS INTEGER) * 1000 FROM animals;
        INSERT OR IGNORE INTO pending_sync (entity_type, entity_id, operation, updated_at)
            SELECT 'vaccination', id, 'upsert', CAST(strftime('%s', 'now') AS INTEGER) * 1000 FROM vaccinations;
        INSERT OR IGNORE INTO pending_sync (entity_type, entity_id, operation, updated_at)
            SELECT 'alert', id, 'upsert', CAST(strftime('%s', 'now') AS INTEGER) * 1000 FROM alerts;
    """

    private const val ADD_VET_ASSESSMENT_COLUMNS = """
        ALTER TABLE symptom_reports ADD COLUMN assigned_vet_id TEXT DEFAULT '';
        ALTER TABLE symptom_reports ADD COLUMN ai_risk_category TEXT DEFAULT '';
        ALTER TABLE symptom_reports ADD COLUMN vet_assessment TEXT DEFAULT '';
        ALTER TABLE symptom_reports ADD COLUMN village TEXT DEFAULT '';
    """

    private const val ADD_QR_AND_DISEASE_COLUMNS = """
        ALTER TABLE symptom_reports ADD COLUMN qr_code_id TEXT NOT NULL DEFAULT '';
        ALTER TABLE symptom_reports ADD COLUMN disease_description TEXT NOT NULL DEFAULT '';
    """

    private const val ADD_QR_VERIFIED_COLUMNS = """
        ALTER TABLE symptom_reports ADD COLUMN qr_verified INTEGER NOT NULL DEFAULT 0;
        ALTER TABLE symptom_reports ADD COLUMN verified_at INTEGER;
        ALTER TABLE symptom_reports ADD COLUMN verified_by TEXT;
    """

    private const val ADD_RESOLUTION_COLUMNS = """
        ALTER TABLE symptom_reports ADD COLUMN resolved_at INTEGER;
        ALTER TABLE symptom_reports ADD COLUMN resolved_by TEXT;
        ALTER TABLE symptom_reports ADD COLUMN resolution_note TEXT;
    """

    private const val FARMERS_TABLE = """
        CREATE TABLE IF NOT EXISTS farmers (
            id TEXT PRIMARY KEY NOT NULL,
            phone TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );
    """

    private const val INITIAL_SCHEMA = """
        CREATE TABLE IF NOT EXISTS animals (
            id TEXT PRIMARY KEY NOT NULL,
            owner_farmer_id TEXT NOT NULL,
            species TEXT NOT NULL,
            name TEXT NOT NULL,
            qr_code_id TEXT NOT NULL UNIQUE,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS vaccinations (
            id TEXT PRIMARY KEY NOT NULL,
            animal_id TEXT NOT NULL REFERENCES animals(id),
            vaccine_name TEXT NOT NULL,
            date_given INTEGER NOT NULL,
            next_due INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS symptom_reports (
            id TEXT PRIMARY KEY NOT NULL,
            animal_id TEXT NOT NULL REFERENCES animals(id),
            farmer_id TEXT NOT NULL,
            symptoms TEXT NOT NULL,
            photo_local_path TEXT NOT NULL,
            photo_remote_url TEXT,
            latitude REAL NOT NULL,
            longitude REAL NOT NULL,
            risk_score INTEGER NOT NULL,
            risk_breakdown TEXT NOT NULL,
            status TEXT NOT NULL CHECK (status IN ('reported', 'vet_assigned', 'examined', 'sample_sent', 'confirmed', 'resolved')),
            synced INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL,
            assigned_vet_id TEXT NOT NULL DEFAULT '',
            ai_risk_category TEXT NOT NULL DEFAULT '',
            vet_assessment TEXT NOT NULL DEFAULT '',
            village TEXT NOT NULL DEFAULT ''
        );
        CREATE TABLE IF NOT EXISTS vets (
            id TEXT PRIMARY KEY NOT NULL,
            name TEXT NOT NULL,
            phone TEXT NOT NULL,
            assigned_village TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS alerts (
            id TEXT PRIMARY KEY NOT NULL,
            recipient_role TEXT NOT NULL,
            recipient_id TEXT NOT NULL,
            message TEXT NOT NULL,
            read INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS pashu_farmer_profiles (
            farmer_id TEXT PRIMARY KEY NOT NULL REFERENCES farmers(id),
            animal_count INTEGER NOT NULL DEFAULT 0,
            village TEXT NOT NULL,
            pincode TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS pashu_visit_verifications (
            id TEXT PRIMARY KEY NOT NULL,
            report_id TEXT NOT NULL REFERENCES symptom_reports(id),
            scanned_qr_code_id TEXT NOT NULL,
            latitude REAL NOT NULL,
            longitude REAL NOT NULL,
            assessment TEXT NOT NULL,
            matched INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL
        );
    """
}
