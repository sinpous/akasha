plugins { id("akasha.android.library") }

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
}
