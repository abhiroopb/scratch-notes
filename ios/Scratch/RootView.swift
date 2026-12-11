import ScratchKit
import SwiftUI

/// Notes in the sidebar, the open note or the scratch draft beside them. On iPhone the split collapses and opens on
/// the draft, with the notes one tap back.
struct RootView: View {
    @Environment(AppModel.self) private var model
    @State private var column: NavigationSplitViewColumn = .detail
    @State private var visibility: NavigationSplitViewVisibility = .all

    var body: some View {
        @Bindable var model = model
        NavigationSplitView(columnVisibility: $visibility, preferredCompactColumn: $column) {
            Sidebar()
        } detail: {
            NavigationStack {
                Group {
                    switch model.pane ?? .scratch {
                    case .scratch: ScratchView()
                    case .note(let id): NoteView(id: id).id(id)
                    case .upcoming: UpcomingView()
                    case .archive: ArchiveView()
                    case .trash: TrashView()
                    case .tags: TagsView()
                    case .settings: SettingsView()
                    }
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
        .onAppear { if model.pane == nil { column = .sidebar } }
        .onChange(of: model.pane) { _, p in if p != nil { column = .detail } }
        .overlay(alignment: .bottom) {
            if let notice = model.notice {
                Text(notice)
                    .font(.callout)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(.thinMaterial, in: Capsule())
                    .padding(.bottom, 70)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: notice) {
                        try? await Task.sleep(nanoseconds: 3_000_000_000)
                        if model.notice == notice { model.notice = nil }
                    }
                    .accessibilityAddTraits(.updatesFrequently)
            }
        }
        .animation(.default, value: model.notice)
        .alert("Notes set aside", isPresented: Binding(get: { model.setAsideNotice != nil },
                                                      set: { if !$0 { model.setAsideNotice = nil } })) {
            Button("OK") {}
        } message: {
            Text(model.setAsideNotice ?? "")
        }
    }
}

struct Sidebar: View {
    @Environment(AppModel.self) private var model
    @State private var query = ""
    @State private var tag: String?

    var body: some View {
        @Bindable var model = model
        let notes = tag.map { model.data.notes(taggedWith: $0) } ?? model.data.search(query)
        let upcoming = model.data.upcoming().count
        List(selection: $model.pane) {
            Section {
                Label("Scratch", systemImage: "square.and.pencil").tag(Pane.scratch)
                Label {
                    HStack {
                        Text("Upcoming")
                        Spacer()
                        if upcoming > 0 { Text("\(upcoming)").foregroundStyle(.secondary) }
                    }
                } icon: {
                    Image(systemName: "bell")
                }
                .tag(Pane.upcoming)
            }
            if !model.data.tagCounts.isEmpty && query.isEmpty {
                Section {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            tagChip(nil, "All")
                            ForEach(model.data.tagCounts.prefix(20), id: \.name) { tagChip($0.name, "#\($0.name)") }
                        }
                    }
                    .listRowInsets(EdgeInsets(top: 4, leading: 12, bottom: 4, trailing: 12))
                }
            }
            Section(tag.map { "#\($0)" } ?? (query.isEmpty ? "Notes" : "Results")) {
                if notes.isEmpty {
                    Text(query.isEmpty ? "Saved notes show up here." : "No notes match.")
                        .foregroundStyle(.secondary)
                }
                ForEach(notes) { note in
                    NoteRow(note: note)
                        .tag(Pane.note(note.syncId))
                        .swipeActions(edge: .trailing) {
                            Button("Archive", systemImage: "archivebox") { model.archive([note.syncId]) }.tint(.indigo)
                            Button("Trash", systemImage: "trash", role: .destructive) { model.trash([note.syncId]) }
                        }
                        .swipeActions(edge: .leading) {
                            Button(note.pinned ? "Unpin" : "Pin", systemImage: note.pinned ? "pin.slash" : "pin") {
                                model.setPinned(note.syncId, !note.pinned)
                            }
                            .tint(.orange)
                        }
                        .contextMenu {
                            Button(note.pinned ? "Unpin" : "Pin", systemImage: "pin") { model.setPinned(note.syncId, !note.pinned) }
                            Button("Archive", systemImage: "archivebox") { model.archive([note.syncId]) }
                            Button("Move to trash", systemImage: "trash", role: .destructive) { model.trash([note.syncId]) }
                        }
                }
            }
            Section {
                Label("Tags", systemImage: "number").tag(Pane.tags)
                Label("Archive", systemImage: "archivebox").tag(Pane.archive)
                Label("Trash", systemImage: "trash").tag(Pane.trash)
                Label("Settings", systemImage: "gearshape").tag(Pane.settings)
            }
        }
        .listStyle(.sidebar)
        .searchable(text: $query, prompt: "Search notes and tags")
        .onChange(of: query) { _, q in if !q.isEmpty { tag = nil } }
        .navigationTitle("Notes")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("New note", systemImage: "plus") { model.newNote() }
            }
        }
    }

    func tagChip(_ name: String?, _ label: String) -> some View {
        Button(label) { tag = name }
            .font(.footnote)
            .padding(.horizontal, 10).padding(.vertical, 5)
            .background(tag == name ? Color.primary : Color.secondary.opacity(0.15), in: Capsule())
            .foregroundStyle(tag == name ? Color(uiColor: .systemBackground) : Color.primary)
            .buttonStyle(.plain)
            .accessibilityAddTraits(tag == name ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

struct NoteRow: View {
    let note: Note

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline) {
                Text(note.title).font(.headline).lineLimit(1)
                Spacer()
                if note.pinned {
                    Image(systemName: "pin.fill").font(.caption2).foregroundStyle(.secondary).accessibilityLabel("Pinned")
                }
            }
            let preview = Notes.preview(note)
            if !preview.isEmpty {
                Text(preview).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
            }
            if let at = note.eventAtUtc {
                SchedulePill(label: DateDetector.format(millis: at, allDay: note.eventAllDay), suggested: false)
                    .padding(.top, 2)
            }
            HStack {
                Text(Notes.relativeTime(note.updatedAt)).font(.caption).foregroundStyle(.secondary)
                Spacer()
                ForEach(note.tags.prefix(3), id: \.name) { t in
                    Text("#\(t.name)").font(.caption).foregroundStyle(.secondary)
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(Color.secondary.opacity(0.12), in: Capsule())
                }
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

/// Scheduled notes by day, soonest first.
struct UpcomingView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        let notes = model.data.upcoming()
        let days = Dictionary(grouping: notes) { n in
            DateDetector.format(millis: n.eventAtUtc!, allDay: true, zone: Notes.zoneFor(n))
        }
        let order = notes.map { DateDetector.format(millis: $0.eventAtUtc!, allDay: true, zone: Notes.zoneFor($0)) }
            .reduce(into: [String]()) { if !$0.contains($1) { $0.append($1) } }
        List {
            if notes.isEmpty {
                ContentUnavailableView("Nothing scheduled", systemImage: "bell",
                                       description: Text("Dates you type, like \"friday at 3pm\", show up here once you set them."))
            }
            ForEach(order, id: \.self) { day in
                Section(day) {
                    ForEach(days[day] ?? []) { n in
                        Button {
                            model.pane = .note(n.syncId)
                        } label: {
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(n.title).foregroundStyle(.primary)
                                    if !n.eventAllDay {
                                        Text(DateDetector.format(millis: n.eventAtUtc!, allDay: false)).font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                Spacer()
                                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.tertiary)
                            }
                        }
                        .tint(.primary)
                    }
                }
            }
        }
        .navigationTitle("Upcoming")
    }
}

struct ArchiveView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        List {
            if model.data.archived.isEmpty {
                ContentUnavailableView("Nothing archived", systemImage: "archivebox",
                                       description: Text("Swipe a note left to archive it. It leaves your notes and search, and stays here."))
            }
            ForEach(model.data.archived) { n in
                NoteRow(note: n)
                    .swipeActions(edge: .leading) {
                        Button("Unarchive", systemImage: "tray.and.arrow.up") { model.unarchive([n.syncId]) }.tint(.indigo)
                    }
                    .swipeActions(edge: .trailing) {
                        Button("Trash", systemImage: "trash", role: .destructive) { model.trash([n.syncId]) }
                    }
                    .contextMenu {
                        Button("Unarchive", systemImage: "tray.and.arrow.up") { model.unarchive([n.syncId]) }
                        Button("Move to trash", systemImage: "trash", role: .destructive) { model.trash([n.syncId]) }
                    }
            }
        }
        .navigationTitle("Archive")
    }
}

struct TrashView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmEmpty = false

    var body: some View {
        List {
            if model.data.trash.isEmpty {
                ContentUnavailableView("Trash is empty", systemImage: "trash")
            } else {
                Text(model.settings.trashDays > 0
                     ? "Notes here are deleted for good after \(model.settings.trashDays) days."
                     : "Notes here stay until you delete them.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            ForEach(model.data.trash) { n in
                NoteRow(note: n)
                    .swipeActions(edge: .leading) {
                        Button("Restore", systemImage: "arrow.uturn.backward") { model.restore([n.syncId]) }.tint(.green)
                    }
                    .swipeActions(edge: .trailing) {
                        Button("Delete", systemImage: "trash.slash", role: .destructive) { model.deleteForever([n.syncId]) }
                    }
                    .contextMenu {
                        Button("Restore", systemImage: "arrow.uturn.backward") { model.restore([n.syncId]) }
                        Button("Delete for good", systemImage: "trash.slash", role: .destructive) { model.deleteForever([n.syncId]) }
                    }
            }
        }
        .navigationTitle("Trash")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("Empty", role: .destructive) { confirmEmpty = true }.disabled(model.data.trash.isEmpty)
            }
        }
        .confirmationDialog("Delete \(model.data.trash.count) notes for good?", isPresented: $confirmEmpty,
                            titleVisibility: .visible) {
            Button("Empty trash", role: .destructive) { model.emptyTrash() }
        }
    }
}

struct TagsView: View {
    @Environment(AppModel.self) private var model
    @State private var renaming: String?
    @State private var newName = ""

    var body: some View {
        List {
            if model.data.tagCounts.isEmpty {
                ContentUnavailableView("No tags yet", systemImage: "number",
                                       description: Text("Add tags to a note, or let AI suggest them."))
            }
            ForEach(model.data.tagCounts, id: \.name) { t in
                HStack {
                    Text("#\(t.name)")
                    Spacer()
                    Text("\(t.count)").foregroundStyle(.secondary)
                }
                .swipeActions {
                    Button("Delete", systemImage: "trash", role: .destructive) { model.deleteTag(t.name) }
                    Button("Rename", systemImage: "pencil") {
                        newName = t.name
                        renaming = t.name
                    }
                }
                .contextMenu {
                    Button("Rename", systemImage: "pencil") {
                        newName = t.name
                        renaming = t.name
                    }
                    Button("Delete", systemImage: "trash", role: .destructive) { model.deleteTag(t.name) }
                }
            }
        }
        .navigationTitle("Tags")
        .alert("Rename tag", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("name", text: $newName).textInputAutocapitalization(.never)
            Button("Rename") { if let old = renaming { model.renameTag(old, newName) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Notes with both tags keep one.")
        }
    }
}

extension Notes {
    static func zoneFor(_ n: Note) -> TimeZone { n.eventZone.flatMap(TimeZone.init(identifier:)) ?? .current }
}
