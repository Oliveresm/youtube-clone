// Page routes do not exist as files: the single-page app resolves them in the
// browser. A path with a file extension is left alone, so a missing file is a 404.
function handler(event) {
  var request = event.request;
  var lastSegment = request.uri.split('/').pop();

  if (lastSegment.indexOf('.') === -1) {
    request.uri = '/index.html';
  }

  return request;
}
