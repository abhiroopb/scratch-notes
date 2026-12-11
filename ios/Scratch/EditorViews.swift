import ScratchKit
import SwiftUI

/// The home screen: the scratch draft. Type, then Save to file it as a note.
struct ScratchView: View {
    @Environment(AppModel.self) private var model
    @State private var toggleMarker = false
    @State private var picking = false
    @State private var undo: String?

    var body: some View {
        let schedule = model.draftSchedule
        VStack(alignment: .leading, spacing: 0) {
            NoteTextView(text: Binding(get: { model.draftBody }, set: { model.setDraft($0) }),
                         placeholder: "Start typing…", focusOnAppear: !model.sample && model.draftBody.isEmpty,
                         toggleMarker: $toggleMarker)
                .padding(.horizontal)
            if let schedule {
                HStack {
                    SchedulePill(label: DateDetector.format(millis: schedule.atUtc, allDay: schedule.allDay),
                                 suggested: !schedule.picked)
                    if schedule.picked {
                        Button("Clear", systemImage: "xmark") { model.setDraftSchedule(nil, allDay: false) }
                            .labelStyle(.iconOnly).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(.horizontal).padding(.bottom, 6)
            }
            if let undo {
                UndoBar(text: "Cleared") {
                    model.setDraft(undo)
                    self.undo = nil
                }
            }
            EditorToolbar(toggleMarker: $toggleMarker, picking: $picking, pinned: model.data.draft?.pinned ?? false,
                          onPin: { model.toggleDraftPin() }, voice: true)
        }
        .navigationTitle("Scratch")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("Save") {
                    model.saveDraft()
                    undo = nil
                }
                .bold()
                .disabled(model.draftBody.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            ToolbarItem(placement: .secondaryAction) {
                Button("Clear", systemImage: "trash", role: .destructive) { undo = model.clearDraft() }
                    .disabled(model.draftBody.isEmpty)
            }
        }
        .sheet(isPresented: $picking) {
            ScheduleSheet(initial: schedule.map { ($0.atUtc, $0.allDay) }) { at, allDay in
                model.setDraftSchedule(at, allDay: allDay)
            }
        }
        .task(id: undo) {
            guard undo != nil else { return }
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            undo = nil
        }
    }
}

/// One saved note: its text, title, tags and schedule.
struct NoteView: View {
    @Environment(AppModel.self) private var model
    let id: String
    @State private var toggleMarker = false
    @State private var picking = false
    @State private var renaming = false
    @State private var addingTag = false
    @State private var newTitle = ""
    @State private var newTag = ""

    var body: some View {
        if let note = model.data.note(id) {
            content(note)
        } else {
            ContentUnavailableView("Note deleted", systemImage: "note.text")
        }
    }

    func suggestedDate(_ note: Note) -> DetectedDate? {
        guard let found = DateDetector.detect(note.body), found.utcMillis != note.dismissedEventAtUtc else { return nil }
        return found
    }

    @ViewBuilder
    func content(_ note: Note) -> some View {
        let suggestion: DetectedDate? = note.eventAtUtc == nil ? suggestedDate(note) : nil
        VStack(alignment: .leading, spacing: 0) {
            if note.titleSource != .fallback,
               note.title.trimmingCharacters(in: .whitespaces)
                != (note.body.split(separator: "\n", maxSplits: 1).first.map(String.init) ?? "").trimmingCharacters(in: .whitespaces) {
                Button {
                    newTitle = note.title
                    renaming = true
                } label: {
                    Text(note.title).font(.title2.bold()).foregroundStyle(.primary).multilineTextAlignment(.leading)
                }
                .buttonStyle(.plain)
                .accessibilityHint("Rename")
                .padding([.horizontal, .top])
            }
            if note.enrichStatus == .running {
                Label("Tidying up…", systemImage: "sparkles").font(.caption).foregroundStyle(.secondary).padding(.horizontal)
            } else if note.enrichStatus == .failed, let error = note.enrichError {
                Label(error, systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(.secondary)
                    .padding(.horizontal)
            }
            NoteTextView(text: Binding(get: { model.data.note(id)?.body ?? "" }, set: { model.update(id, body: $0) }),
                         placeholder: "Empty note", toggleMarker: $toggleMarker)
                .padding(.horizontal)
            if let at = note.eventAtUtc {
                HStack {
                    SchedulePill(label: DateDetector.format(millis: at, allDay: note.eventAllDay), suggested: false)
                    Button("Clear", systemImage: "xmark") { model.setSchedule(id, at: nil, allDay: false) }
                        .labelStyle(.iconOnly).font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(.horizontal).padding(.bottom, 6)
            } else if let suggestion {
                HStack(spacing: 8) {
                    Button {
                        model.setSchedule(id, at: suggestion.utcMillis, allDay: suggestion.allDay)
                    } label: {
                        Label("Remind \(suggestion.display)?", systemImage: "bell.badge")
                    }
                    .buttonStyle(.bordered).controlSize(.small)
                    Button("Dismiss", systemImage: "xmark") { model.dismissSuggestion(id, suggestion.utcMillis) }
                        .labelStyle(.iconOnly).font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(.horizontal).padding(.bottom, 6)
            }
            TagStrip(tags: note.tags, onRemove: { model.removeTag(id, $0) }, onAdd: {
                newTag = ""
                addingTag = true
            })
            EditorToolbar(toggleMarker: $toggleMarker, picking: $picking, pinned: note.pinned,
                          onPin: { model.setPinned(id, !note.pinned) }, voice: false)
        }
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .secondaryAction) {
                Button("Rename", systemImage: "pencil") {
                    newTitle = note.titleSource == .fallback ? "" : note.title
                    renaming = true
                }
            }
            ToolbarItem(placement: .secondaryAction) {
                Button("Archive", systemImage: "archivebox") { model.archive([id]) }
            }
            ToolbarItem(placement: .secondaryAction) {
                Button("Move to trash", systemImage: "trash", role: .destructive) { model.trash([id]) }
            }
            if model.aiReady {
                ToolbarItem(placement: .secondaryAction) {
                    Button("Refresh title and tags", systemImage: "sparkles") { model.enrich(id) }
                }
            }
        }
        .sheet(isPresented: $picking) {
            ScheduleSheet(initial: note.eventAtUtc.map { ($0, note.eventAllDay) }) { at, allDay in
                model.setSchedule(id, at: at, allDay: allDay)
            }
        }
        .alert("Title", isPresented: $renaming) {
            TextField("Follows the first line", text: $newTitle)
            Button("Save") { model.setTitle(id, newTitle) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Leave it empty to use the note's first line.")
        }
        .alert("Add a tag", isPresented: $addingTag) {
            TextField("tag", text: $newTag).textInputAutocapitalization(.never)
            Button("Add") { model.addTag(id, newTag) }
            Button("Cancel", role: .cancel) {}
        }
        .onDisappear { model.enrich(id) }
    }
}

/// Checklist, schedule, pin and voice buttons above the keyboard.
struct EditorToolbar: View {
    @Environment(AppModel.self) private var model
    @Binding var toggleMarker: Bool
    @Binding var picking: Bool
    let pinned: Bool
    let onPin: () -> Void
    let voice: Bool

    var body: some View {
        HStack(spacing: 22) {
            Button("Checklist item", systemImage: "checklist") { toggleMarker = true }
            Button("Schedule", systemImage: "calendar.badge.clock") { picking = true }
            Button(pinned ? "Unpin" : "Pin", systemImage: pinned ? "pin.fill" : "pin") { onPin() }
            if voice {
                if model.transcribing {
                    ProgressView().accessibilityLabel("Transcribing")
                } else if model.recording {
                    Button("Stop recording", systemImage: "stop.circle.fill") { model.stopRecording() }
                        .foregroundStyle(.red)
                        .symbolEffect(.pulse)
                } else {
                    Button("Voice note", systemImage: "mic") { Task { await model.startRecording() } }
                }
            }
            Spacer()
        }
        .labelStyle(.iconOnly)
        .font(.title3)
        .padding(.horizontal)
        .padding(.vertical, 10)
        .background(.bar)
    }
}

struct SchedulePill: View {
    let label: String
    let suggested: Bool

    var body: some View {
        Label(label, systemImage: suggested ? "calendar" : "bell.fill")
            .font(.footnote.weight(.medium))
            .padding(.horizontal, 10).padding(.vertical, 4)
            .background(suggested ? Color.secondary.opacity(0.15) : Color.red.opacity(0.9), in: Capsule())
            .foregroundStyle(suggested ? Color.primary : Color.white)
            .accessibilityLabel(suggested ? "Found date: \(label)" : "Reminder: \(label)")
    }
}

struct TagStrip: View {
    let tags: [NoteTag]
    let onRemove: (String) -> Void
    let onAdd: () -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(tags, id: \.name) { tag in
                    Button {
                        onRemove(tag.name)
                    } label: {
                        HStack(spacing: 4) {
                            Text("#\(tag.name)")
                            Image(systemName: "xmark").font(.caption2)
                        }
                    }
                    .accessibilityLabel("Remove tag \(tag.name)")
                    .chip()
                }
                Button("+ tag", action: onAdd).chip(dim: true)
            }
            .padding(.horizontal)
            .padding(.vertical, 6)
        }
    }
}

extension View {
    func chip(dim: Bool = false) -> some View {
        font(.footnote)
            .padding(.horizontal, 10).padding(.vertical, 5)
            .background(Color.secondary.opacity(dim ? 0.08 : 0.16), in: Capsule())
            .foregroundStyle(dim ? Color.secondary : Color.primary)
            .buttonStyle(.plain)
    }
}

struct UndoBar: View {
    let text: String
    let onUndo: () -> Void

    var body: some View {
        HStack {
            Text(text)
            Spacer()
            Button("Undo", action: onUndo).bold()
        }
        .padding(12)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
        .padding(.horizontal)
        .padding(.bottom, 6)
    }
}

/// Picks a day, and a time unless it is all day.
struct ScheduleSheet: View {
    @Environment(\.dismiss) private var dismiss
    let initial: (Int64, Bool)?
    let onPick: (Int64?, Bool) -> Void
    @State private var date = Date()
    @State private var allDay = false

    var body: some View {
        NavigationStack {
            Form {
                Toggle("All day", isOn: $allDay)
                DatePicker("When", selection: $date, in: Date().addingTimeInterval(-86_400)...,
                           displayedComponents: allDay ? DatePickerComponents.date : [.date, .hourAndMinute])
                    .datePickerStyle(.graphical)
                if initial != nil {
                    Button("Remove the reminder", role: .destructive) {
                        onPick(nil, false)
                        dismiss()
                    }
                }
            }
            .navigationTitle("Remind me")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Set") {
                        let zone = TimeZone.current
                        var local = LocalDateTime(date, in: zone)
                        if allDay { local = local.date }
                        onPick(local.millis(in: zone), allDay)
                        dismiss()
                    }
                }
            }
            .onAppear {
                if let initial {
                    date = Date(timeIntervalSince1970: TimeInterval(initial.0) / 1000)
                    allDay = initial.1
                } else {
                    date = Calendar.current.date(bySettingHour: 9, minute: 0, second: 0,
                                                 of: Date().addingTimeInterval(86_400)) ?? Date()
                }
            }
        }
        .presentationDetents([.large])
    }
}
