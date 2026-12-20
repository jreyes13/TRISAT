import SwiftUI
import MapKit

struct MapLocationItem: Identifiable {
    let id = UUID()
    let coordinate: CLLocationCoordinate2D
}

struct MiniMapView: View {
    let coordinate: CLLocationCoordinate2D
    /// Fixed map height, or nil to fill the height the parent offers (minimum 160 pt).
    var mapHeight: CGFloat? = 160

    @State private var position: MapCameraPosition = .automatic

    private static let span = MKCoordinateSpan(latitudeDelta: 0.008, longitudeDelta: 0.008)

    private func centerMap() {
        position = .region(MKCoordinateRegion(center: coordinate, span: Self.span))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "map.fill")
                    .foregroundColor(.cyan)
                Text("Geospatial Position Map")
                    .font(.tCaption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
                Spacer()
                Text("DISPLAYED POSITION")
                    .font(.tCaption2)
                    .fontWeight(.bold)
                    .foregroundColor(.cyan)
            }

            Map(position: $position) {
                Marker("Position", coordinate: coordinate)
                    .tint(.cyan)
            }
            .frame(minHeight: mapHeight ?? 160, maxHeight: mapHeight ?? .infinity)
            .cornerRadius(12)
        }
        .padding(12)
        .frame(maxHeight: mapHeight == nil ? .infinity : nil, alignment: .top)
        .background(Color.gray.opacity(0.1))
        .cornerRadius(14)
        .onAppear { centerMap() }
        // Follow both coordinates (the old code only reacted to latitude changes).
        .onChange(of: coordinate.latitude) { centerMap() }
        .onChange(of: coordinate.longitude) { centerMap() }
    }
}
