package io.github.androidbuildautomation.template.toolWindow

import javax.swing.JOptionPane
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.content.ContentFactory
import io.github.androidbuildautomation.ApplicationModule
import io.github.androidbuildautomation.BuildVariant
import io.github.androidbuildautomation.GradleVariantDiscovery
import io.github.androidbuildautomation.PaxAuthentication
import io.github.androidbuildautomation.PaxSigningService
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Locale.getDefault
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JFileChooser
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingConstants
import javax.swing.border.EmptyBorder

class MyToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(
        project: Project, toolWindow: ToolWindow
    ) {
        val content = ContentFactory.getInstance().createContent(
            MyToolWindow(project).getContent(), null, false
        )

        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true

    class MyToolWindow(private val project: Project) {

        private data class GeneratedApk(
            val file: File, val moduleName: String, val variantName: String, val buildType: String
        ) {
            val flavorVariantName: String
                get() = variantName.removeSuffix(buildType)
        }

        private data class VariantGroup(
            val key: String,
            val folderName: String,
            val moduleName: String,
            val apks: List<GeneratedApk>
        )

        private val mainPanel = JBPanel<JBPanel<*>>(BorderLayout(0, 8))

        private val modulesPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }

        private val apkPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }

        private val syncFolderField = JTextField()
        private val uploadFolderField = JTextField()

        private val browseSyncFolderButton = JButton("Browse")
        private val uploadButton = JButton("Upload to Teams")

        private val statusLabel = JBLabel("Ready")

        private val refreshButton = JButton("Refresh")
        private val selectAllButton = JButton("Select All")
        private val clearButton = JButton("Clear Selection")
        private val buildButton = JButton("Build Selected")

        private val debugRadio = JRadioButton("Debug", true)
        private val releaseRadio = JRadioButton("Release")
        private val bothRadio = JRadioButton("Both")

        // PAX Server Authentication credentials
        private val serverUsernameField = JTextField()
        private val serverPasswordField = JPasswordField()

        // PAX application account credentials
        private val paxUsernameField = JTextField()
        private val paxPasswordField = JPasswordField()

        private val signButton = JButton("Sign Release APKs")

        private var modules: List<ApplicationModule> = emptyList()

        private val selectedTasks = mutableSetOf<String>()
        private val expandedModules = mutableSetOf<String>()
        private val apkFiles = mutableListOf<GeneratedApk>()

        private var releaseNotesField: JTextArea? = null
        private var releaseNotesValue: String = ""

        // Original APK absolute path -> signed APK
        private val signedApkFiles = mutableMapOf<String, File>()

        private var isBuilding = false
        private var isUploading = false
        private var isSigning = false

        private val buildType: String
            get() = when {
                debugRadio.isSelected -> "Debug"
                releaseRadio.isSelected -> "Release"
                else -> "Both"
            }

        private fun panelBackground(): Color = JBColor(Color(248, 249, 251), Color(43, 45, 48))

        private fun cardBackground(): Color = JBColor(Color(255, 255, 255), Color(50, 52, 55))

        private fun borderColor(): Color = JBColor(Color(222, 226, 232), Color(70, 73, 78))

        private fun mutedTextColor(): Color = JBColor(Color(105, 112, 122), Color(165, 170, 178))

        private fun styleButton(
            button: JButton, preferredWidth: Int = 0, preferredHeight: Int = 30
        ) {
            button.isFocusable = false
            button.margin = Insets(4, 9, 4, 9)

            if (preferredWidth > 0) {
                button.preferredSize = Dimension(
                    preferredWidth, preferredHeight
                )
                button.minimumSize = Dimension(
                    preferredWidth, preferredHeight
                )
            } else {
                button.preferredSize = Dimension(
                    button.preferredSize.width.coerceAtLeast(80), preferredHeight
                )
            }
        }

        fun getContent() = mainPanel.apply {

            border = EmptyBorder(8, 10, 8, 10)
            background = panelBackground()

            // -------------------------------------------------
            // Header
            // -------------------------------------------------

            val header = JPanel(BorderLayout(8, 0)).apply {
                isOpaque = false
                border = EmptyBorder(0, 2, 5, 2)
            }

            val title = JBLabel("Android Build Automation").apply {
                font = font.deriveFont(Font.BOLD, 16f)
            }

            styleButton(refreshButton, 85, 30)

            header.add(title, BorderLayout.CENTER)
            header.add(refreshButton, BorderLayout.EAST)

            // -------------------------------------------------
            // Build Configuration
            // -------------------------------------------------

            val buildTypePanel = JPanel(
                FlowLayout(FlowLayout.LEFT, 10, 3)
            ).apply {
                isOpaque = false
                border = BorderFactory.createTitledBorder(
                    "Build Configuration"
                )
            }

            ButtonGroup().apply {
                add(debugRadio)
                add(releaseRadio)
                add(bothRadio)
            }

            buildTypePanel.add(debugRadio)
            buildTypePanel.add(releaseRadio)
            buildTypePanel.add(bothRadio)

            // -------------------------------------------------
            // Build actions
            // -------------------------------------------------

            styleButton(selectAllButton, 95, 30)
            styleButton(clearButton, 115, 30)
            styleButton(buildButton, 125, 32)

            val selectionActions = JPanel(
                FlowLayout(FlowLayout.LEFT, 7, 3)
            ).apply {
                isOpaque = false
            }

            selectionActions.add(selectAllButton)
            selectionActions.add(clearButton)
            selectionActions.add(buildButton)

            val topPanel = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
            }

            topPanel.add(header)
            topPanel.add(buildTypePanel)
            topPanel.add(selectionActions)

            add(topPanel, BorderLayout.NORTH)

            // -------------------------------------------------
            // Application Modules
            // -------------------------------------------------

            val modulesScroll = JScrollPane(modulesPanel).apply {
                border = BorderFactory.createTitledBorder(
                    "Application Modules"
                )

                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER

                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED

                verticalScrollBar.unitIncrement = 22
                viewport.background = panelBackground()
            }

            // -------------------------------------------------
            // Tab 1: Generated APKs
            // -------------------------------------------------

            val apkScroll = JScrollPane(apkPanel).apply {
                border = BorderFactory.createEmptyBorder(5, 5, 5, 5)

                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER

                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED

                verticalScrollBar.unitIncrement = 100
                verticalScrollBar.blockIncrement = 400

                isWheelScrollingEnabled = true
                viewport.background = panelBackground()
            }

            val generatedApksTab = JPanel(BorderLayout()).apply {
                isOpaque = false
                add(apkScroll, BorderLayout.CENTER)
            }

            // -------------------------------------------------
            // Tab 2: Delivery
            // -------------------------------------------------

            val deliveryPanel = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                border = EmptyBorder(12, 12, 12, 12)
            }

            val destinationPanel = JPanel(GridBagLayout()).apply {
                border = BorderFactory.createTitledBorder(
                    "OneDrive / SharePoint Destination"
                )
                isOpaque = false
            }

            destinationPanel.add(
                JBLabel("Acceptance folder"), GridBagConstraints().apply {
                    gridx = 0
                    gridy = 0
                    anchor = GridBagConstraints.WEST
                    insets = Insets(8, 7, 8, 10)
                })

            destinationPanel.add(
                syncFolderField, GridBagConstraints().apply {
                    gridx = 1
                    gridy = 0
                    weightx = 1.0
                    fill = GridBagConstraints.HORIZONTAL
                    insets = Insets(8, 0, 8, 7)
                })

            styleButton(browseSyncFolderButton, 78, 30)

            destinationPanel.add(
                browseSyncFolderButton, GridBagConstraints().apply {
                    gridx = 2
                    gridy = 0
                    anchor = GridBagConstraints.EAST
                    insets = Insets(8, 0, 8, 7)
                })

            destinationPanel.add(
                JBLabel("Folder name"), GridBagConstraints().apply {
                    gridx = 0
                    gridy = 1
                    anchor = GridBagConstraints.WEST
                    insets = Insets(8, 7, 8, 10)
                })

            destinationPanel.add(
                uploadFolderField, GridBagConstraints().apply {
                    gridx = 1
                    gridy = 1
                    gridwidth = 2
                    weightx = 1.0
                    fill = GridBagConstraints.HORIZONTAL
                    insets = Insets(8, 0, 8, 7)
                })

            uploadFolderField.toolTipText = "Example: RKI"

            val deliveryDescription = JBLabel(
                "Copy generated APKs and Release Notes to the selected folder."
            ).apply {
                foreground = mutedTextColor()
                border = EmptyBorder(8, 4, 8, 4)
            }

            styleButton(uploadButton, 145, 34)

            val deliveryActions = JPanel(
                FlowLayout(FlowLayout.RIGHT, 8, 5)
            ).apply {
                isOpaque = false
                add(uploadButton)
            }

            deliveryPanel.add(destinationPanel)
            deliveryPanel.add(deliveryDescription)
            deliveryPanel.add(deliveryActions)

            val deliveryScroll = JScrollPane(deliveryPanel).apply {
                border = BorderFactory.createEmptyBorder(5, 5, 5, 5)

                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER

                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED

                verticalScrollBar.unitIncrement = 22
                viewport.background = panelBackground()
            }

            // -------------------------------------------------
            // Tabs
            // -------------------------------------------------

            val tabs = JTabbedPane().apply {
                addTab("Generated APKs", generatedApksTab)
                addTab("Delivery", deliveryScroll)
            }

            // -------------------------------------------------
            // Bottom section and status
            // -------------------------------------------------

            val bottomPanel = JPanel(BorderLayout(0, 4)).apply {
                isOpaque = false
                add(tabs, BorderLayout.CENTER)
            }

            statusLabel.border = EmptyBorder(3, 3, 2, 3)
            statusLabel.foreground = mutedTextColor()

            bottomPanel.add(
                statusLabel, BorderLayout.SOUTH
            )

            // -------------------------------------------------
            // Main split pane
            // -------------------------------------------------

            val splitPane = JSplitPane(
                JSplitPane.VERTICAL_SPLIT, modulesScroll, bottomPanel
            ).apply {
                resizeWeight = 0.36
                isContinuousLayout = true
                border = BorderFactory.createEmptyBorder()
                minimumSize = Dimension(0, 0)
                dividerSize = 6
            }

            add(splitPane, BorderLayout.CENTER)

            ApplicationManager.getApplication().invokeLater {
                splitPane.setDividerLocation(0.36)
            }

            // -------------------------------------------------
            // Listeners
            // -------------------------------------------------

            refreshButton.addActionListener {
                discoverModules()
            }

            debugRadio.addActionListener {
                renderModules()
            }

            releaseRadio.addActionListener {
                renderModules()
            }

            bothRadio.addActionListener {
                renderModules()
            }

            selectAllButton.addActionListener {
                modules.forEach { module ->
                    visibleVariants(module).forEach { variant ->
                        selectedTasks.add(variant.assembleTask)
                    }
                }

                renderModules()
            }

            clearButton.addActionListener {
                selectedTasks.clear()
                renderModules()
                statusLabel.text = "Selection cleared"
            }

            buildButton.addActionListener {
                buildSelected()
            }

            browseSyncFolderButton.addActionListener {
                chooseSyncFolder()
            }

            uploadButton.isEnabled = false

            uploadButton.addActionListener {
                uploadApksToTeams()
            }

            signButton.isEnabled = false

            signButton.addActionListener {
                signReleaseApks()
            }
        }

        private fun saveReleaseNotes() {
            releaseNotesValue = releaseNotesField?.text.orEmpty()
        }

        private fun getVariantGroups(): List<VariantGroup> {

            val duplicateVariantNames = apkFiles.groupBy {
                it.flavorVariantName.lowercase(getDefault())
            }.filterValues { group ->
                group.map { it.moduleName }.distinct().size > 1
            }.keys

            return apkFiles.groupBy {
                val duplicate = duplicateVariantNames.contains(
                    it.flavorVariantName.lowercase(getDefault())
                )

                if (duplicate) {
                    "${it.moduleName}|${it.flavorVariantName}"
                } else {
                    it.flavorVariantName
                }
            }.map { (key, items) ->

                val first = items.first()

                VariantGroup(
                    key = key,
                    folderName = first.flavorVariantName,
                    moduleName = first.moduleName,
                    apks = items
                )
            }
        }

        private fun signReleaseApks() {

            if (isSigning || isBuilding || isUploading) return

            val releaseApks = apkFiles.filter {
                it.buildType.equals("Release", ignoreCase = true)
            }

            if (releaseApks.isEmpty()) {
                statusLabel.text = "No Release APKs available to sign"
                return
            }

            val serverUsername = serverUsernameField.text.trim()
            val serverPassword = String(serverPasswordField.password)
            val paxUsername = paxUsernameField.text.trim()
            val paxPassword = String(paxPasswordField.password)

            if (serverUsername.isBlank() || serverPassword.isBlank() || paxUsername.isBlank() || paxPassword.isBlank()) {
                statusLabel.text = "Please enter all PAX credentials"
                return
            }

            isSigning = true
            setOperationControlsEnabled(false)
            signButton.isEnabled = false

            statusLabel.text = "Signing ${releaseApks.size} Release APK(s)..."

            ApplicationManager.getApplication().executeOnPooledThread {

                val errors = mutableListOf<String>()
                var successCount = 0

                try {
                    val authentication = PaxAuthentication(
                        baseUrl = "https://signing.paxegypt.com:9443",
                        serverUsername = serverUsername,
                        serverPassword = serverPassword,
                        paxUsername = paxUsername,
                        paxPassword = paxPassword
                    )

                    val signingService = PaxSigningService(authentication)

                    releaseApks.forEach { apk ->
                        try {
                            val signedFile = signingService.sign(apk.file)

                            synchronized(signedApkFiles) {
                                signedApkFiles[apk.file.absolutePath] = signedFile
                            }

                            successCount++

                        } catch (e: Exception) {
                            errors.add("${apk.file.name}: ${e.message}")
                        }
                    }

                } catch (e: Exception) {
                    errors.add("Signing initialization failed: ${e.message}")
                }

                ApplicationManager.getApplication().invokeLater {

                    isSigning = false
                    enableControls()

                    statusLabel.text = if (errors.isEmpty()) {
                        "Successfully signed $successCount APK(s)"
                    } else {
                        "Signed $successCount APK(s). " + "${errors.size} failed: ${errors.first()}"
                    }
                }
            }
        }

        private fun uploadApksToTeams() {

            if (isUploading || isBuilding || isSigning) return

            if (apkFiles.isEmpty()) {
                statusLabel.text = "Build APKs before uploading"
                return
            }

            val destinationRoot = File(syncFolderField.text.trim())

            if (!destinationRoot.exists() || !destinationRoot.isDirectory) {
                statusLabel.text = "Please select a valid SharePoint folder"
                return
            }

            val folderName = uploadFolderField.text.trim()

            if (folderName.isBlank() || folderName == "." || folderName == ".." || folderName.any { it in "<>:\"/\\|?*" } || folderName.endsWith(
                    "."
                ) || folderName.endsWith(" ")) {
                statusLabel.text = "Please enter a valid folder name"
                return
            }

            saveReleaseNotes()

            val root = destinationRoot.canonicalFile
            val outerFolder = File(root, folderName).canonicalFile

            if (outerFolder.parentFile != root) {
                statusLabel.text = "Invalid destination folder"
                return
            }

            val groups = getVariantGroups()

            isUploading = true
            setOperationControlsEnabled(false)
            statusLabel.text = "Copying APKs and Release Notes..."

            ApplicationManager.getApplication().executeOnPooledThread {

                try {

                    if (outerFolder.exists() && !outerFolder.isDirectory) {
                        throw IllegalStateException(
                            "$folderName already exists and is not a folder"
                        )
                    }

                    if (!outerFolder.exists() && !outerFolder.mkdirs()) {
                        throw IllegalStateException(
                            "Cannot create folder: $folderName"
                        )
                    }

                    var copiedCount = 0
                    var notesCount = 0

                    // Copy all APKs into their variant/build-type folders.
                    groups.forEach { variantGroup ->

                        val duplicateModuleVariant = groups.count {
                            it.folderName.equals(
                                variantGroup.folderName, ignoreCase = true
                            )
                        } > 1

                        val variantFolder = File(
                            outerFolder, variantGroup.folderName
                        )

                        val actualVariantFolder = if (duplicateModuleVariant) {
                            File(variantFolder, variantGroup.moduleName)
                        } else {
                            variantFolder
                        }

                        val canonicalVariantFolder = actualVariantFolder.canonicalFile

                        if (!canonicalVariantFolder.toPath().startsWith(outerFolder.toPath())) {
                            throw IllegalStateException(
                                "Invalid variant destination"
                            )
                        }

                        if (!canonicalVariantFolder.exists() && !canonicalVariantFolder.mkdirs()) {
                            throw IllegalStateException(
                                "Cannot create variant folder"
                            )
                        }

                        variantGroup.apks.forEach { item ->

                            if (!item.file.exists()) {
                                throw IllegalStateException(
                                    "APK not found: ${item.file.name}"
                                )
                            }

                            val targetFolder = File(
                                canonicalVariantFolder, item.buildType
                            ).canonicalFile

                            if (!targetFolder.toPath()
                                    .startsWith(canonicalVariantFolder.toPath())
                            ) {
                                throw IllegalStateException(
                                    "Invalid destination path"
                                )
                            }

                            if (!targetFolder.exists() && !targetFolder.mkdirs()) {
                                throw IllegalStateException(
                                    "Cannot create folder: $targetFolder"
                                )
                            }

                            // Copy original APK.
                            val destinationApk = File(
                                targetFolder, item.file.name
                            )

                            Files.copy(
                                item.file.toPath(),
                                destinationApk.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )

                            copiedCount++

                            // Copy signed APK beside original Release APK.
                            if (item.buildType.equals(
                                    "Release", ignoreCase = true
                                )
                            ) {

                                val signedFile = synchronized(signedApkFiles) {
                                    signedApkFiles[item.file.absolutePath]
                                }

                                if (signedFile != null && signedFile.exists()) {

                                    val signedDestination = File(
                                        targetFolder, signedFile.name
                                    )

                                    Files.copy(
                                        signedFile.toPath(),
                                        signedDestination.toPath(),
                                        StandardCopyOption.REPLACE_EXISTING
                                    )

                                    copiedCount++
                                }
                            }
                        }
                    }

                    // Save ONE shared Release Notes file in the main folder.
                    val notes = releaseNotesValue.trim()

                    if (notes.isNotBlank()) {

                        val notesFile = File(
                            outerFolder, "release-notes.txt"
                        )

                        Files.write(
                            notesFile.toPath(), notes.toByteArray(StandardCharsets.UTF_8)
                        )

                        notesCount = 1
                    }

                    ApplicationManager.getApplication().invokeLater {

                        isUploading = false
                        enableControls()

                        val message = """
        Files copied successfully!

        APK files: $copiedCount
        Release Notes: $notesCount

        Destination:
        ${outerFolder.absolutePath}

        OneDrive will sync the files to Teams.
    """.trimIndent()

                        statusLabel.text = "Files copied successfully"

                        JOptionPane.showMessageDialog(
                            mainPanel, message, "Upload Completed", JOptionPane.INFORMATION_MESSAGE
                        )
                    }

                } catch (e: Exception) {

                    ApplicationManager.getApplication().invokeLater {

                        isUploading = false
                        enableControls()

                        statusLabel.text = "Upload failed: ${e.message}"

                        JOptionPane.showMessageDialog(
                            mainPanel,
                            "Could not copy files.\n\nReason: ${e.message}",
                            "Upload Failed",
                            JOptionPane.ERROR_MESSAGE
                        )
                    }
                }
            }
        }

        private fun setOperationControlsEnabled(enabled: Boolean) {

            uploadButton.isEnabled = enabled && apkFiles.isNotEmpty()

            buildButton.isEnabled = enabled
            refreshButton.isEnabled = enabled
            selectAllButton.isEnabled = enabled
            clearButton.isEnabled = enabled
            browseSyncFolderButton.isEnabled = enabled

            signButton.isEnabled = enabled && apkFiles.any {
                it.buildType.equals("Release", ignoreCase = true)
            }
        }

        private fun chooseSyncFolder() {

            val chooser = JFileChooser().apply {
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
                dialogTitle = "Select SharePoint Acceptance Folder"
            }

            if (chooser.showOpenDialog(mainPanel) == JFileChooser.APPROVE_OPTION) {
                syncFolderField.text = chooser.selectedFile.absolutePath
            }
        }

        private fun visibleVariants(
            module: ApplicationModule
        ): List<BuildVariant> {

            return when (buildType) {

                "Debug" -> module.variants.filter {
                    it.name.endsWith("Debug", ignoreCase = true)
                }

                "Release" -> module.variants.filter {
                    it.name.endsWith("Release", ignoreCase = true)
                }

                else -> module.variants
            }
        }

        private fun discoverModules() {

            if (isBuilding || isUploading || isSigning) return

            refreshButton.isEnabled = false
            buildButton.isEnabled = false
            signButton.isEnabled = false

            statusLabel.text = "Discovering modules..."

            modulesPanel.removeAll()
            modulesPanel.revalidate()
            modulesPanel.repaint()

            ApplicationManager.getApplication().executeOnPooledThread {

                try {
                    val discovered = GradleVariantDiscovery(project).discover()

                    ApplicationManager.getApplication().invokeLater {

                        modules = discovered
                        selectedTasks.clear()
                        expandedModules.clear()

                        renderModules()

                        statusLabel.text = "Found ${modules.size} application module(s)"

                        enableControls()
                    }

                } catch (e: Exception) {

                    ApplicationManager.getApplication().invokeLater {

                        statusLabel.text = "Discovery failed: ${e.message}"

                        enableControls()
                    }
                }
            }
        }

        private fun renderModules() {

            modulesPanel.removeAll()

            modules.forEach { module ->

                val moduleContainer = JPanel(BorderLayout(0, 3)).apply {
                    isOpaque = true
                    background = cardBackground()
                    border = BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(borderColor()), EmptyBorder(5, 7, 5, 7)
                    )
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
                }

                val variants = visibleVariants(module)

                val variantsPanel = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    border = EmptyBorder(3, 12, 3, 3)
                }

                variants.forEach { variant ->

                    val checkBox = JCheckBox(
                        variant.name, selectedTasks.contains(variant.assembleTask)
                    ).apply {
                        isOpaque = false
                        alignmentX = Component.LEFT_ALIGNMENT
                    }

                    checkBox.addActionListener {

                        if (checkBox.isSelected) {
                            selectedTasks.add(variant.assembleTask)
                        } else {
                            selectedTasks.remove(variant.assembleTask)
                        }

                        updateSelectionStatus()
                    }

                    variantsPanel.add(checkBox)
                }

                val expanded = expandedModules.contains(module.gradlePath)

                variantsPanel.isVisible = expanded

                val toggleButton = JButton(
                    "${if (expanded) "▾" else "▸"}   " + "${module.name}   (${variants.size} variants)"
                ).apply {
                    horizontalAlignment = SwingConstants.LEFT
                    isFocusable = false
                    isContentAreaFilled = false
                    isBorderPainted = false
                    margin = Insets(4, 5, 4, 5)
                    font = font.deriveFont(Font.BOLD, 13f)
                }

                toggleButton.addActionListener {

                    if (expandedModules.contains(module.gradlePath)) {
                        expandedModules.remove(module.gradlePath)
                    } else {
                        expandedModules.add(module.gradlePath)
                    }

                    renderModules()
                }

                moduleContainer.add(
                    toggleButton, BorderLayout.NORTH
                )

                moduleContainer.add(
                    variantsPanel, BorderLayout.CENTER
                )

                modulesPanel.add(moduleContainer)
                modulesPanel.add(javax.swing.Box.createVerticalStrut(6))
            }

            modulesPanel.revalidate()
            modulesPanel.repaint()

            updateSelectionStatus()
        }

        private fun updateSelectionStatus() {
            statusLabel.text = "${selectedTasks.size} variant(s) selected"
        }

        private fun buildSelected() {

            if (isBuilding || isUploading || isSigning) return

            val tasks = selectedTasks.toList()

            if (tasks.isEmpty()) {
                statusLabel.text = "Please select at least one variant"
                return
            }

            isBuilding = true
            setOperationControlsEnabled(false)

            statusLabel.text = "Building ${tasks.size} variant(s)..."

            ApplicationManager.getApplication().executeOnPooledThread {

                try {
                    runGradleTasks(tasks)

                    val generatedApks = findGeneratedApks(tasks)

                    ApplicationManager.getApplication().invokeLater {

                        showApkFiles(generatedApks)

                        statusLabel.text = if (generatedApks.isEmpty()) {
                            "BUILD SUCCESSFUL - No APK files found"
                        } else {
                            "BUILD SUCCESSFUL - " + "${generatedApks.size} APK(s) generated"
                        }

                        isBuilding = false
                        enableControls()
                    }

                } catch (e: Exception) {

                    ApplicationManager.getApplication().invokeLater {

                        statusLabel.text = "BUILD FAILED: ${e.message}"

                        isBuilding = false
                        enableControls()
                    }
                }
            }
        }

        private fun findGeneratedApks(
            tasks: List<String>
        ): List<GeneratedApk> {

            val found = mutableListOf<GeneratedApk>()

            tasks.forEach { task ->

                val modulePath = task.substringBeforeLast(":")
                val variantTask = task.substringAfterLast(":")
                val variantName = variantTask.removePrefix("assemble")

                val buildType = when {

                    variantName.endsWith(
                        "Debug", ignoreCase = true
                    ) -> "Debug"

                    variantName.endsWith(
                        "Release", ignoreCase = true
                    ) -> "Release"

                    else -> return@forEach
                }

                val projectPath = project.basePath ?: return@forEach

                val moduleDirectory = File(
                    projectPath, modulePath.removePrefix(":").replace(":", File.separator)
                )

                val apkDirectory = File(
                    moduleDirectory, "build/outputs/apk"
                )

                if (!apkDirectory.exists()) return@forEach

                val normalizedVariant =
                    variantName.lowercase(getDefault()).replace("-", "").replace("_", "")

                val matchingApks = apkDirectory.walkTopDown().filter { apk ->
                    apk.isFile && apk.extension.equals("apk", true)
                }.filter { apk ->

                    val relativePath =
                        apk.relativeTo(apkDirectory).parentFile?.path.orEmpty()
                            .lowercase(getDefault())
                            .replace("/", "").replace("\\", "").replace("-", "").replace("_", "")

                    relativePath.contains(normalizedVariant)
                }.toList()

                matchingApks.forEach { apk ->

                    found.add(
                        GeneratedApk(
                            file = apk,
                            moduleName = modulePath.substringAfterLast(":"),
                            variantName = variantName,
                            buildType = buildType
                        )
                    )
                }
            }

            return found.distinctBy {
                it.file.absolutePath
            }
        }

        private fun showApkFiles(files: List<GeneratedApk>) {

            saveReleaseNotes()

            apkFiles.clear()
            apkFiles.addAll(files)

            synchronized(signedApkFiles) {
                signedApkFiles.clear()
            }

            apkPanel.removeAll()
            releaseNotesField = null

            fun formatVariantName(value: String): String {
                return value.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
                                .replace(Regex("[^A-Za-z0-9]+"), "_").trim('_')
                    .lowercase(getDefault())
            }

            apkPanel.layout = BoxLayout(apkPanel, BoxLayout.Y_AXIS)
            apkPanel.isOpaque = false

            if (files.isEmpty()) {

                val emptyPanel = JPanel(BorderLayout()).apply {
                    isOpaque = false
                    border = EmptyBorder(25, 12, 25, 12)
                }

                emptyPanel.add(
                    JBLabel(
                        "No APK files found. Build a variant to see generated APKs."
                    ), BorderLayout.CENTER
                )

                apkPanel.add(emptyPanel)

            } else {

                val groups = getVariantGroups()

                groups.forEach { variantGroup ->

                    val duplicateName = groups.count {
                        it.folderName.equals(
                            variantGroup.folderName, ignoreCase = true
                        )
                    } > 1

                    val displayName = formatVariantName(
                        variantGroup.folderName
                    )

                    val groupPanel = JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.Y_AXIS)
                        isOpaque = true
                        background = cardBackground()

                        border = BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(borderColor()), EmptyBorder(9, 10, 9, 10)
                        )

                        alignmentX = Component.LEFT_ALIGNMENT
                        maximumSize = Dimension(
                            Int.MAX_VALUE, Int.MAX_VALUE
                        )
                    }

                    val headerPanel = JPanel(BorderLayout()).apply {
                        isOpaque = false
                        alignmentX = Component.LEFT_ALIGNMENT
                        maximumSize = Dimension(
                            Int.MAX_VALUE, 25
                        )
                    }

                    val titleLabel = JBLabel(displayName).apply {
                        font = font.deriveFont(Font.BOLD, 13f)
                    }

                    headerPanel.add(
                        titleLabel, BorderLayout.WEST
                    )

                    if (duplicateName) {
                        val moduleLabel = JBLabel(
                            variantGroup.moduleName
                        ).apply {
                            foreground = mutedTextColor()
                            font = font.deriveFont(11f)
                        }

                        headerPanel.add(
                            moduleLabel, BorderLayout.EAST
                        )
                    }

                    groupPanel.add(headerPanel)
                    groupPanel.add(
                        javax.swing.Box.createVerticalStrut(6)
                    )

                    variantGroup.apks.forEach { item ->

                        val row = JPanel(BorderLayout(8, 0)).apply {
                            isOpaque = true
                            background = cardBackground()

                            border = BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(borderColor()),
                                EmptyBorder(5, 8, 5, 8)
                            )

                            alignmentX = Component.LEFT_ALIGNMENT

                            preferredSize = Dimension(500, 40)
                            minimumSize = Dimension(180, 40)
                            maximumSize = Dimension(
                                Int.MAX_VALUE, 40
                            )
                        }

                        val infoLabel = JBLabel(
                            if (duplicateName) {
                                item.buildType
                            } else {
                                "${item.moduleName}  •  ${item.buildType}"
                            }
                        ).apply {
                            font = font.deriveFont(12f)
                            toolTipText = item.file.absolutePath
                        }

                        row.add(
                            infoLabel, BorderLayout.CENTER
                        )

                        val openButton = JButton("Open").apply {
                            preferredSize = Dimension(65, 27)
                            minimumSize = Dimension(65, 27)
                            maximumSize = Dimension(65, 27)
                            isFocusable = false
                            toolTipText = "Open APK location"
                        }

                        openButton.addActionListener {

                            try {
                                val absolutePath = item.file.absolutePath

                                when {
                                    System.getProperty("os.name").lowercase(getDefault()).contains("win") -> {

                                        ProcessBuilder(
                                            "explorer.exe", "/select,", absolutePath
                                        ).start()
                                    }

                                    System.getProperty("os.name").lowercase(getDefault()).contains("mac") -> {

                                        ProcessBuilder(
                                            "open", "-R", absolutePath
                                        ).start()
                                    }

                                    else -> {
                                        Desktop.getDesktop().open(
                                            item.file.parentFile
                                        )
                                    }
                                }

                            } catch (e: Exception) {
                                statusLabel.text = "Could not open APK location: ${e.message}"
                            }
                        }

                        row.add(
                            openButton, BorderLayout.EAST
                        )

                        groupPanel.add(row)

                        groupPanel.add(
                            javax.swing.Box.createVerticalStrut(4)
                        )
                    }

                    apkPanel.add(groupPanel)

                    apkPanel.add(
                        javax.swing.Box.createVerticalStrut(8)
                    )
                }
            }

            // -------------------------------------------------
            // ONE SHARED RELEASE NOTES FIELD
            // -------------------------------------------------

            val notesPanel = JPanel(BorderLayout(0, 6)).apply {
                isOpaque = true
                background = cardBackground()

                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(borderColor()), EmptyBorder(10, 10, 10, 10)
                )

                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(
                    Int.MAX_VALUE, Int.MAX_VALUE
                )
            }

            val notesHeader = JPanel(BorderLayout()).apply {
                isOpaque = false
            }

            val notesLabel = JBLabel("Release Notes").apply {
                font = font.deriveFont(Font.BOLD, 13f)
            }

            val notesHint = JBLabel(
                "Shared for all generated APKs"
            ).apply {
                foreground = mutedTextColor()
                font = font.deriveFont(11f)
            }

            notesHeader.add(notesLabel, BorderLayout.WEST)
            notesHeader.add(notesHint, BorderLayout.EAST)

            notesPanel.add(
                notesHeader, BorderLayout.NORTH
            )

            val notesArea = JTextArea(releaseNotesValue).apply {
                lineWrap = true
                wrapStyleWord = true
                rows = 4
                columns = 30
                margin = Insets(7, 8, 7, 8)
                toolTipText = "Enter release notes for all generated APKs"
            }

            releaseNotesField = notesArea

            val notesScroll = JScrollPane(notesArea).apply {
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER

                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED

                verticalScrollBar.unitIncrement = 30
                verticalScrollBar.blockIncrement = 100

                preferredSize = Dimension(300, 100)
                minimumSize = Dimension(100, 100)
                maximumSize = Dimension(
                    Int.MAX_VALUE, 100
                )
            }

            notesPanel.add(
                notesScroll, BorderLayout.CENTER
            )

            apkPanel.add(notesPanel)

            enableControls()

            apkPanel.revalidate()
            apkPanel.repaint()
        }

        private fun enableControls() {

            val enabled = !isBuilding && !isUploading && !isSigning

            buildButton.isEnabled = enabled
            refreshButton.isEnabled = enabled
            selectAllButton.isEnabled = enabled
            clearButton.isEnabled = enabled
            browseSyncFolderButton.isEnabled = enabled

            uploadButton.isEnabled = enabled && apkFiles.isNotEmpty()

            signButton.isEnabled = enabled && apkFiles.any {
                it.buildType.equals("Release", ignoreCase = true)
            }
        }

        private fun runGradleTasks(
            tasks: List<String>
        ): String {

            val projectDirectory = File(
                project.basePath ?: throw IllegalStateException(
                    "Project path not found"
                )
            )

            val isWindows = System.getProperty("os.name").lowercase(getDefault()).contains("win")

            val wrapper = File(
                projectDirectory, if (isWindows) "gradlew.bat" else "gradlew"
            )

            if (!wrapper.exists()) {
                throw IllegalStateException(
                    "Gradle Wrapper not found"
                )
            }

            val command = mutableListOf<String>()

            if (isWindows) {
                command.add("cmd")
                command.add("/c")
            }

            command.add(wrapper.absolutePath)
            command.addAll(tasks)

            // Force Gradle to execute all requested tasks every time.
            command.add("--rerun-tasks")

            command.add("--console=plain")

            val process =
                ProcessBuilder(command).directory(projectDirectory).redirectErrorStream(true)
                    .start()

            val outputFuture = CompletableFuture.supplyAsync {
                process.inputStream.bufferedReader().use {
                    it.readText()
                }
            }

            val completed = process.waitFor(
                30, TimeUnit.MINUTES
            )

            if (!completed) {
                process.destroyForcibly()
                throw IllegalStateException("Build timed out")
            }

            val output = outputFuture.get(
                10, TimeUnit.SECONDS
            )

            if (process.exitValue() != 0) {
                throw IllegalStateException(
                    output.takeLast(3000)
                )
            }

            return output
        }
    }
}