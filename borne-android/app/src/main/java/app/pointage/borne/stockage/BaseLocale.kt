package app.pointage.borne.stockage

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "pointages", indices = [Index("synchronise"), Index("matricule", "instant_ms")])
data class PointageEntite(
    @PrimaryKey val uuid: String,
    val matricule: String,
    val horodatage: String,
    @ColumnInfo(name = "instant_ms") val instantMs: Long,
    val type: String,
    val score: Float,
    @ColumnInfo(name = "hors_ligne") val horsLigne: Boolean,
    val synchronise: Int = 0,
    val annule: Boolean = false,
    val erreur: String? = null,
)

@Entity(tableName = "tentatives", indices = [Index("synchronise")])
data class TentativeEntite(
    @PrimaryKey val uuid: String,
    val horodatage: String,
    @ColumnInfo(name = "instant_ms") val instantMs: Long,
    val motif: String,
    @ColumnInfo(name = "matricule_suppose") val matriculeSuppose: String?,
    val score: Float,
    @ColumnInfo(name = "hors_ligne") val horsLigne: Boolean,
    val synchronise: Int = 0,
)

@Entity(tableName = "annulations")
data class AnnulationEntite(
    @PrimaryKey val uuid: String,
    @ColumnInfo(name = "instant_ms") val instantMs: Long,
    val synchronise: Int = 0,
)

@Dao
interface FileDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun inserer(p: PointageEntite)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun inserer(t: TentativeEntite)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun inserer(a: AnnulationEntite)

    @Query("SELECT * FROM pointages WHERE uuid = :uuid") fun pointage(uuid: String): PointageEntite?
    @Query("UPDATE pointages SET annule = 1 WHERE uuid = :uuid") fun marquerAnnule(uuid: String)
    @Query("UPDATE pointages SET synchronise = 3 WHERE uuid = :uuid") fun retirerDeLaFile(uuid: String)

    @Query("SELECT * FROM pointages WHERE matricule = :matricule AND instant_ms >= :depuis AND annule = 0 " +
        "ORDER BY instant_ms DESC LIMIT 1")
    fun dernierPointage(matricule: String, depuis: Long): PointageEntite?

    @Query("SELECT * FROM pointages WHERE synchronise = 0 ORDER BY instant_ms LIMIT :limite")
    fun pointagesEnAttente(limite: Int): List<PointageEntite>
    @Query("SELECT * FROM tentatives WHERE synchronise = 0 ORDER BY instant_ms LIMIT :limite")
    fun tentativesEnAttente(limite: Int): List<TentativeEntite>
    @Query("SELECT uuid FROM annulations WHERE synchronise = 0 ORDER BY uuid LIMIT :limite")
    fun annulationsEnAttente(limite: Int): List<String>

    @Query("UPDATE pointages SET synchronise = 1 WHERE uuid IN (:uuids) AND synchronise = 0")
    fun pointagesTransmis(uuids: List<String>)
    @Query("UPDATE pointages SET synchronise = 2, erreur = :erreur WHERE uuid = :uuid")
    fun pointageRefuse(uuid: String, erreur: String)
    @Query("UPDATE tentatives SET synchronise = 1 WHERE uuid IN (:uuids)") fun tentativesTransmises(uuids: List<String>)
    @Query("UPDATE annulations SET synchronise = 1 WHERE uuid IN (:uuids)") fun annulationsTraitees(uuids: List<String>)

    @Query("SELECT COUNT(*) FROM pointages WHERE synchronise = 0") fun nbEnAttente(): Int

    @Query("DELETE FROM pointages WHERE synchronise != 0 AND instant_ms < :avant") fun purgerPointages(avant: Long)
    @Query("DELETE FROM tentatives WHERE synchronise != 0 AND instant_ms < :avant") fun purgerTentatives(avant: Long)
    @Query("DELETE FROM annulations WHERE synchronise != 0 AND instant_ms < :avant") fun purgerAnnulations(avant: Long)
}

@Database(entities = [PointageEntite::class, TentativeEntite::class, AnnulationEntite::class], version = 1,
    exportSchema = false)
abstract class BaseLocale : RoomDatabase() {
    abstract fun file(): FileDao

    companion object {
        fun ouvrir(contexte: Context): BaseLocale =
            Room.databaseBuilder(contexte, BaseLocale::class.java, "file-borne.db").build()
    }
}

/** Implémentation Room de [Stockage]. Appels bloquants : jamais depuis le fil principal. */
class StockageRoom(private val base: BaseLocale, private val horlogeMs: () -> Long = System::currentTimeMillis) : Stockage {
    private val dao = base.file()

    override fun ajouterPointage(p: Pointage) = dao.inserer(
        PointageEntite(p.uuid, p.matricule, p.horodatage, p.instantMs, p.type, p.score, p.horsLigne))

    override fun ajouterTentative(t: Tentative) = dao.inserer(
        TentativeEntite(t.uuid, t.horodatage, horlogeMs(), t.motif, t.matriculeSuppose, t.score, t.horsLigne))

    override fun annuler(uuid: String) = base.runInTransaction {
        val p = dao.pointage(uuid) ?: return@runInTransaction
        dao.marquerAnnule(uuid)
        if (p.synchronise == 0) dao.retirerDeLaFile(uuid)
        else dao.inserer(AnnulationEntite(uuid, horlogeMs()))
    }

    override fun dernierPointageDepuis(matricule: String, depuisMs: Long) =
        dao.dernierPointage(matricule, depuisMs)?.versPointage()

    override fun pointagesEnAttente(limite: Int) = dao.pointagesEnAttente(limite).map { it.versPointage() }
    override fun tentativesEnAttente(limite: Int) = dao.tentativesEnAttente(limite).map {
        Tentative(it.uuid, it.horodatage, it.motif, it.matriculeSuppose, it.score, it.horsLigne)
    }
    override fun annulationsEnAttente(limite: Int) = dao.annulationsEnAttente(limite)

    override fun marquerPointages(transmis: Collection<String>, refuses: Map<String, String>) = base.runInTransaction {
        if (transmis.isNotEmpty()) dao.pointagesTransmis(transmis.toList())
        // Refusé par le serveur : conservé localement pour analyse, plus jamais renvoyé.
        refuses.forEach { (uuid, erreur) -> dao.pointageRefuse(uuid, erreur) }
    }

    override fun marquerTentatives(transmises: Collection<String>) {
        if (transmises.isNotEmpty()) dao.tentativesTransmises(transmises.toList())
    }

    override fun marquerAnnulations(traitees: Collection<String>) {
        if (traitees.isNotEmpty()) dao.annulationsTraitees(traitees.toList())
    }

    override fun nbEnAttente() = dao.nbEnAttente()

    override fun purger(avantMs: Long) = base.runInTransaction {
        dao.purgerPointages(avantMs); dao.purgerTentatives(avantMs); dao.purgerAnnulations(avantMs)
    }

    override fun toutEffacer() = base.clearAllTables()

    private fun PointageEntite.versPointage() = Pointage(uuid, matricule, horodatage, instantMs, type, score, horsLigne)
}
