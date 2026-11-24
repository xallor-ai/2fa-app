package com.xallor.app

/** Typed host navigation state; unknown persisted/action keys fail closed to Home. */
enum class AppRoute(val key: String) {
    Home("home"),
    Settings("settings"),
    Detail("detail"),
    Groups("groups"),
    GroupEdit("groupEdit"),
    GroupDelete("groupDelete"),
    Account("account"),
    Migrate("migrate"),
    Scan("scan"),
    ImportReview("importReview"),
    Add("add"),
    Uri("uri"),
    Backup("backup"),
    Restore("restore"),
    About("about");

    companion object {
        fun fromKey(key: String): AppRoute = entries.firstOrNull { it.key == key } ?: Home
    }
    fun back(groupsFrom: AppRoute = Home, importGoogle: Boolean = false): AppRoute = when (this) {
        Groups -> groupsFrom; GroupEdit -> Groups; GroupDelete -> GroupEdit
        About, Backup, Restore, Migrate, Account -> Settings
        Scan, ImportReview -> if (importGoogle) Migrate else Home
        Home, Detail, Add, Uri, Settings -> Home
    }
}
