package app.pointage.borne.stockage

/** Implémentation en mémoire de [Stockage], même sémantique que StockageRoom, pour les tests JVM. */
class StockageMemoire : Stockage {
    data class Ligne(val p: Pointage, var etat: Int = 0, var annule: Boolean = false, var erreur: String? = null)
    val pointages = LinkedHashMap<String, Ligne>()
    val tentatives = LinkedHashMap<String, Pair<Tentative, Int>>()
    val annulations = LinkedHashMap<String, Int>()

    override fun ajouterPointage(p: Pointage) { pointages.putIfAbsent(p.uuid, Ligne(p)) }
    override fun ajouterTentative(t: Tentative) { tentatives.putIfAbsent(t.uuid, t to 0) }
    override fun annuler(uuid: String) {
        val l = pointages[uuid] ?: return
        l.annule = true
        if (l.etat == 0) l.etat = 3 else annulations.putIfAbsent(uuid, 0)
    }
    override fun dernierPointageDepuis(matricule: String, depuisMs: Long) = pointages.values
        .filter { it.p.matricule == matricule && it.p.instantMs >= depuisMs && !it.annule }
        .maxByOrNull { it.p.instantMs }?.p
    override fun pointagesEnAttente(limite: Int) =
        pointages.values.filter { it.etat == 0 }.sortedBy { it.p.instantMs }.take(limite).map { it.p }
    override fun tentativesEnAttente(limite: Int) = tentatives.values.filter { it.second == 0 }.take(limite).map { it.first }
    override fun annulationsEnAttente(limite: Int) = annulations.filterValues { it == 0 }.keys.sorted().take(limite)
    override fun marquerPointages(transmis: Collection<String>, refuses: Map<String, String>) {
        transmis.forEach { u -> pointages[u]?.takeIf { it.etat == 0 }?.etat = 1 }
        refuses.forEach { (u, e) -> pointages[u]?.let { it.etat = 2; it.erreur = e } }
    }
    override fun marquerTentatives(transmises: Collection<String>) =
        transmises.forEach { u -> tentatives[u]?.let { tentatives[u] = it.first to 1 } }
    override fun marquerAnnulations(traitees: Collection<String>) = traitees.forEach { annulations[it] = 1 }
    override fun nbEnAttente() = pointages.values.count { it.etat == 0 }
    override fun purger(avantMs: Long) { pointages.values.removeIf { it.etat != 0 && it.p.instantMs < avantMs } }
    override fun toutEffacer() { pointages.clear(); tentatives.clear(); annulations.clear() }
}
