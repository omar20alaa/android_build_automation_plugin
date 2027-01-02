package io.github.androidbuildautomation.template.services

import com.intellij.openapi.project.Project

class MyProjectService(
    private val project: Project
) {
    fun getProjectName(): String = project.name
}
