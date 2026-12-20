package com.kvelidelivery.app.ui.screens

import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kvelidelivery.app.cloud.CloudApi
import org.json.JSONArray
import org.json.JSONObject

private const val RESTAURANT_LAT = 56.150997
private const val RESTAURANT_LON = 47.249829

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveMapScreen(
    locations: List<CloudApi.DriverLocation>,
    error: String?,
    sharing: Boolean,
    onBack: () -> Unit,
    onStartSharing: () -> Unit,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    val locationsJson = remember(locations) {
        JSONArray().apply {
            locations.forEach { item ->
                put(JSONObject().apply {
                    put("driver", item.driverNumber)
                    put("name", item.displayName)
                    put("lat", item.latitude)
                    put("lon", item.longitude)
                    put("accuracy", (item.accuracyM ?: 0.0))
                    put("updated", item.recordedAt.take(16).replace('T', ' '))
                })
            }
        }.toString()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Карта водителей") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, contentDescription = "Назад") } },
                actions = { IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, contentDescription = "Обновить") } }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Квели", style = MaterialTheme.typography.titleMedium)
                    Text("ул. Михаила Сеспеля, 11", style = MaterialTheme.typography.bodySmall)
                    Text("На карте показываются координаты устройств, переданные в течение последних 3 минут.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onStartSharing) {
                            Icon(Icons.Rounded.GpsFixed, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (sharing) "Местоположение включено" else "Передавать мое местоположение")
                        }
                        Text("${locations.size}/3 на карте", style = MaterialTheme.typography.labelMedium)
                    }
                    TimedMessage(
                        message = error,
                        tone = MessageTone.Error
                    )
                }
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = {
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webChromeClient = WebChromeClient()
                        webViewClient = WebViewClient()
                        loadDataWithBaseURL("https://www.openstreetmap.org", mapHtml(locationsJson), "text/html", "UTF-8", null)
                    }
                },
                update = { web -> web.evaluateJavascript("window.updateDrivers && window.updateDrivers($locationsJson);", null) }
            )
        }
    }
}

private fun mapHtml(initialLocations: String) = """
<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0,user-scalable=no">
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
<style>html,body,#map{height:100%;margin:0;background:#0b1020}.leaflet-popup-content-wrapper{border-radius:12px}.legend{background:#17213a;color:#fff;padding:10px 12px;border-radius:12px;font:14px sans-serif}</style>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script></head><body><div id="map"></div><script>
const restaurant=[$RESTAURANT_LAT,$RESTAURANT_LON];
const map=L.map('map').setView(restaurant,13);
L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'© OpenStreetMap'}).addTo(map);
L.marker(restaurant).addTo(map).bindPopup('<b>Квели</b><br>ул. Михаила Сеспеля, 11');
let markers={}; let routes={};
window.updateDrivers=function(rows){
  const active=new Set();
  rows.forEach(d=>{active.add(String(d.driver));const key=String(d.driver);const ll=[d.lat,d.lon];
    if(!markers[key]) markers[key]=L.marker(ll).addTo(map); else markers[key].setLatLng(ll);
    markers[key].bindPopup('<b>Водитель №'+d.driver+'</b><br>'+d.name+'<br>Точность: '+Math.round(d.accuracy||0)+' м<br>Обновлено: '+d.updated);
    fetch('https://router.project-osrm.org/route/v1/driving/'+d.lon+','+d.lat+';'+restaurant[1]+','+restaurant[0]+'?overview=false').then(r=>r.json()).then(j=>{
      if(j.routes&&j.routes.length){const km=(j.routes[0].distance/1000).toFixed(1);const min=Math.round(j.routes[0].duration/60);markers[key].bindTooltip('№'+d.driver+' · '+km+' км · '+min+' мин',{permanent:true,direction:'top'});}
    }).catch(()=>{});
  });
  Object.keys(markers).forEach(k=>{if(!active.has(k)){map.removeLayer(markers[k]);delete markers[k];}});
};
window.updateDrivers($initialLocations);
</script></body></html>
""".replace("$RESTAURANT_LAT", RESTAURANT_LAT.toString()).replace("$RESTAURANT_LON", RESTAURANT_LON.toString()).replace("$initialLocations", initialLocations)
