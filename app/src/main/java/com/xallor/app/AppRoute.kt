package com.xallor.app

/** Typed host navigation state; unknown persisted/action keys fail closed to Home. */
@JvmInline
value class AppRoute private constructor(val key: String) {
    companion object {
        val Home = AppRoute("home")
        val Settings = AppRoute("settings")
        val Detail = AppRoute("detail")
        val Groups = AppRoute("groups")
        val GroupEdit = AppRoute("groupEdit")
        val GroupDelete = AppRoute("groupDelete")
        val Account = AppRoute("account")
        val Migrate = AppRoute("migrate")
        val Scan = AppRoute("scan")
        val ImportReview = AppRoute("importReview")
        val Add = AppRoute("add")
        val Uri = AppRoute("uri")
        val Backup = AppRoute("backup")
        val Restore = AppRoute("restore")
        val About = AppRoute("about")
        val entries = listOf(Home, Settings, Detail, Groups, GroupEdit, GroupDelete, Account, Migrate, Scan, ImportReview, Add, Uri, Backup, Restore, About)

        fun fromKey(key: String): AppRoute = when (key) {
            Home.key -> Home; Settings.key -> Settings; Detail.key -> Detail
            Groups.key -> Groups; GroupEdit.key -> GroupEdit; GroupDelete.key -> GroupDelete
            Account.key -> Account; Migrate.key -> Migrate; Scan.key -> Scan
            ImportReview.key -> ImportReview; Add.key -> Add; Uri.key -> Uri
            Backup.key -> Backup; Restore.key -> Restore; About.key -> About
            else -> Home
        }
    }
    fun back(groupsFrom: AppRoute = Home, importGoogle: Boolean = false): AppRoute = when (this) {
        Groups -> groupsFrom; GroupEdit -> Groups; GroupDelete -> GroupEdit
        About, Backup, Restore, Migrate, Account -> Settings
        Scan, ImportReview -> if (importGoogle) Migrate else Home
        else -> Home
    }
}
