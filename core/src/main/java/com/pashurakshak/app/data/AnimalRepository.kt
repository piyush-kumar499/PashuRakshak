package com.pashurakshak.app.data

import com.pashurakshak.app.data.local.Animal
import com.pashurakshak.app.data.local.TursoClient
import com.pashurakshak.app.data.local.long
import com.pashurakshak.app.data.local.string
import com.pashurakshak.app.data.sync.SyncEngine
import tech.turso.libsql.Row

class AnimalRepository(
    private val db: TursoClient,
    private val pendingSync: PendingSyncRepository,
) {

    suspend fun insert(animal: Animal) {
        insertRow(animal)
        pendingSync.enqueueUpsert(PendingSyncRepository.EntityType.ANIMAL, animal.id)
        SyncEngine.requestPush()
    }

    private suspend fun insertRow(animal: Animal) {
        db.execute(
            "INSERT INTO animals (id, owner_farmer_id, species, name, qr_code_id, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            animal.id,
            animal.ownerFarmerId,
            animal.species,
            animal.name,
            animal.qrCodeId,
            animal.createdAt,
        )
    }

    suspend fun getAll(): List<Animal> =
        db.query("SELECT * FROM animals ORDER BY created_at DESC") { it.toAnimal() }

    suspend fun getById(id: String): Animal? =
        db.query("SELECT * FROM animals WHERE id = ?", id) { it.toAnimal() }.firstOrNull()

    suspend fun getByQrCode(qrCodeId: String): Animal? =
        db.query("SELECT * FROM animals WHERE qr_code_id = ?", qrCodeId) { it.toAnimal() }.firstOrNull()

    suspend fun update(animal: Animal) {
        db.execute(
            "UPDATE animals SET owner_farmer_id = ?, species = ?, name = ?, qr_code_id = ?, " +
                "created_at = ? WHERE id = ?",
            animal.ownerFarmerId,
            animal.species,
            animal.name,
            animal.qrCodeId,
            animal.createdAt,
            animal.id,
        )
        pendingSync.enqueueUpsert(PendingSyncRepository.EntityType.ANIMAL, animal.id)
        SyncEngine.requestPush()
    }

    suspend fun delete(id: String) {
        val reportIds = db.query(
            "SELECT id FROM symptom_reports WHERE animal_id = ?",
            id,
        ) { it.string(0) }
        val vaccinationIds = db.query(
            "SELECT id FROM vaccinations WHERE animal_id = ?",
            id,
        ) { it.string(0) }

        // Local foreign keys are enforced (PRAGMA foreign_keys = ON), so the
        // dependent rows must be removed before the animal itself. Visit
        // verifications reference reports, so they go first.
        db.execute(
            "DELETE FROM pashu_visit_verifications WHERE report_id IN " +
                "(SELECT id FROM symptom_reports WHERE animal_id = ?)",
            id,
        )
        db.execute("DELETE FROM symptom_reports WHERE animal_id = ?", id)
        db.execute("DELETE FROM vaccinations WHERE animal_id = ?", id)
        db.execute("DELETE FROM animals WHERE id = ?", id)

        // Tombstones keep the next pull from re-inserting what we just removed
        // and let the backend clear the rows even when the animal delete lands
        // later. The server cascades the same tree, so the child deletes that
        // follow are idempotent 404s.
        reportIds.forEach {
            pendingSync.enqueueDelete(PendingSyncRepository.EntityType.REPORT, it)
        }
        vaccinationIds.forEach {
            pendingSync.enqueueDelete(PendingSyncRepository.EntityType.VACCINATION, it)
        }
        pendingSync.enqueueDelete(PendingSyncRepository.EntityType.ANIMAL, id)
        SyncEngine.requestPush()
    }

    /** Insert-if-missing (remote pull) — never enqueue the pulled row for re-upload. */
    suspend fun insertIfAbsent(animal: Animal) {
        val exists = db.query("SELECT id FROM animals WHERE id = ?", animal.id) { it[0] }.isNotEmpty()
        if (!exists) {
            runCatching { insertRow(animal) }
        }
    }

    /** Upsert from a remote pull — updates an existing row without enqueueing it. */
    suspend fun upsertFromRemote(animal: Animal) {
        val existing = getById(animal.id)
        if (existing == null) {
            runCatching { insertRow(animal) }
        } else if (existing != animal) {
            runCatching {
                db.execute(
                    "UPDATE animals SET owner_farmer_id = ?, species = ?, name = ?, " +
                        "qr_code_id = ?, created_at = ? WHERE id = ?",
                    animal.ownerFarmerId,
                    animal.species,
                    animal.name,
                    animal.qrCodeId,
                    animal.createdAt,
                    animal.id,
                )
            }
        }
    }

    // Column order must match the animals CREATE TABLE order (SELECT *).
    private fun Row.toAnimal() = Animal(
        id = string(0),
        ownerFarmerId = string(1),
        species = string(2),
        name = string(3),
        qrCodeId = string(4),
        createdAt = long(5),
    )
}
